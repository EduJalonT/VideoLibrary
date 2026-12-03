package com.videolibrary.app;

import android.content.ContentUris;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Carga miniaturas (MediaStore, archivos, URL) y detecta etiquetas (cámara lenta, HDR) en segundo plano. */
final class ThumbLoader {
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService thumbPool = Executors.newFixedThreadPool(3);
    private final ExecutorService tagPool = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache;
    private final Set<String> failed = ConcurrentHashMap.newKeySet();
    private final Map<Long, String> tags = new ConcurrentHashMap<>();
    private final Set<Long> tagPending = ConcurrentHashMap.newKeySet();
    private final Runnable onTagsChanged;
    private boolean notifyScheduled;

    ThumbLoader(Context ctx, Runnable onTagsChanged) {
        this.ctx = ctx.getApplicationContext();
        this.onTagsChanged = onTagsChanged;
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 6);
        cache = new LruCache<String, Bitmap>(maxKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
    }

    /** Devuelve true si hay (o puede haber) miniatura para esta entrada. */
    boolean load(final ImageView iv, final Entry e) {
        final String key;
        if (e.posterUrl != null) key = "u:" + e.posterUrl;
        else if (e.thumbId >= 0) key = "m:" + e.thumbId;
        else if (e.thumbPath != null) key = "f:" + e.thumbPath;
        else if (e.thumbUrl != null) key = "u:" + e.thumbUrl;
        else {
            iv.setTag(null);
            iv.setImageDrawable(null);
            return false;
        }
        iv.setTag(key);
        Bitmap cached = cache.get(key);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return true;
        }
        iv.setImageDrawable(null);
        if (failed.contains(key)) return false;
        final long id = e.posterUrl != null ? -1 : e.thumbId;
        final String path = e.posterUrl != null ? null : e.thumbPath;
        final String url = e.posterUrl != null ? e.posterUrl : e.thumbUrl;
        thumbPool.execute(() -> {
            Bitmap bm = null;
            // Las miniaturas de red (SMB, UPnP, pósters) se guardan en disco: no se vuelven a descargar
            final boolean persist = !key.startsWith("m:") && !(path != null && !path.startsWith("smb://"));
            try {
                if (persist) bm = diskCached(ctx, key);
                if (bm != null) {
                    // ya estaba en disco
                } else if (id >= 0) {
                    Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                    bm = ctx.getContentResolver().loadThumbnail(uri, new Size(384, 384), null);
                } else if (path != null && path.startsWith("smb://")) {
                    // Fotograma de un vídeo en carpeta SMB, leído por el servidor local
                    MediaMetadataRetriever r = new MediaMetadataRetriever();
                    try {
                        r.setDataSource(SmbProxy.get(ctx).url(path), new java.util.HashMap<>());
                        bm = r.getScaledFrameAtTime(15_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 216);
                        if (bm == null) bm = r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 216);
                    } finally {
                        r.release();
                    }
                } else if (path != null) {
                    bm = ThumbnailUtils.createVideoThumbnail(new File(path), new Size(384, 384), null);
                } else {
                    bm = download(url);
                }
                if (bm != null && persist) saveDisk(ctx, key, bm);
            } catch (Throwable ignored) {
            }
            final Bitmap result = bm;
            if (result != null) cache.put(key, result);
            else failed.add(key);
            main.post(() -> {
                if (key.equals(iv.getTag()) && result != null) iv.setImageBitmap(result);
            });
        });
        return true;
    }

    // ------------------------------------------------------------------ caché en disco

    private static File diskFile(Context c, String key) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format(java.util.Locale.ROOT, "%02x", b));
            File dir = new File(c.getCacheDir(), "thumbs");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            return new File(dir, sb + ".jpg");
        } catch (Exception e) {
            return null;
        }
    }

    /** Miniatura guardada en disco para esta clave, o null. */
    static Bitmap diskCached(Context c, String key) {
        if (key == null) return null;
        File f = diskFile(c, key);
        if (f == null || !f.isFile()) return null;
        //noinspection ResultOfMethodCallIgnored
        f.setLastModified(System.currentTimeMillis());
        return BitmapFactory.decodeFile(f.getAbsolutePath());
    }

    private static void saveDisk(Context c, String key, Bitmap bm) {
        File f = diskFile(c, key);
        if (f == null) return;
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            bm.compress(Bitmap.CompressFormat.JPEG, 85, out);
        } catch (Exception ignored) {
        }
        trimDisk(f.getParentFile(), 120L * 1024 * 1024);
    }

    private static long lastTrim;

    /** Mantiene la caché por debajo de un tamaño, borrando las miniaturas menos usadas. */
    private static synchronized void trimDisk(File dir, long max) {
        if (System.currentTimeMillis() - lastTrim < 60_000) return;
        lastTrim = System.currentTimeMillis();
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= max) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= max * 0.8) break;
            total -= f.length();
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static Bitmap download(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(8000);
        try (InputStream in = c.getInputStream()) {
            byte[] data = readAll(in);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= 384 && o.outHeight / (sample * 2) >= 216) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } finally {
            c.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > 8 * 1024 * 1024) break;
        }
        return bos.toByteArray();
    }

    /** Devuelve las etiquetas ya calculadas, o null si aún no están (y las pide). */
    String tagsFor(final long id) {
        String t = tags.get(id);
        if (t != null) return t;
        if (tagPending.add(id)) {
            tagPool.execute(() -> {
                tags.put(id, detect(id));
                scheduleNotify();
            });
        }
        return null;
    }

    private String detect(long id) {
        Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            StringBuilder sb = new StringBuilder();
            String fps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE);
            if (fps != null) {
                try {
                    if (Float.parseFloat(fps) >= 100f) sb.append("Cámara lenta");
                } catch (NumberFormatException ignored) {
                }
            }
            String transfer = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER);
            if (transfer != null) {
                try {
                    int tr = Integer.parseInt(transfer);
                    if (tr == MediaFormat.COLOR_TRANSFER_ST2084 || tr == MediaFormat.COLOR_TRANSFER_HLG) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append("HDR");
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void scheduleNotify() {
        main.post(() -> {
            if (notifyScheduled) return;
            notifyScheduled = true;
            main.postDelayed(() -> {
                notifyScheduled = false;
                onTagsChanged.run();
            }, 400);
        });
    }

    void clearMemory() {
        cache.evictAll();
    }
}
