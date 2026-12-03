package com.videolibrary.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.format.Formatter;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;

import jcifs.smb.SmbFile;

/** Descarga vídeos de la red (SMB, UPnP/http) a «Películas/Vídeo» del teléfono, con notificación de progreso. */
public class DownloadService extends Service {
    static final String EXTRA_URIS = "uris", EXTRA_TITLES = "titles";
    private static final String ACTION_CANCEL = "com.videolibrary.app.DL_CANCEL";
    private static final String CH = "downloads";
    private static final int NID = 8;

    private static final class Job {
        final String uri, title;
        Job(String u, String t) { uri = u; title = t; }
    }

    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cancel;
    private Thread worker;
    private NotificationManager nm;
    private int done, failed;

    static void enqueue(Context c, ArrayList<String> uris, ArrayList<String> titles) {
        Intent i = new Intent(c, DownloadService.class);
        i.putStringArrayListExtra(EXTRA_URIS, uris);
        i.putStringArrayListExtra(EXTRA_TITLES, titles);
        c.startForegroundService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "Descargas", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NID, build("Preparando descarga…", "", 0, 0, true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            cancel = true;
            synchronized (queue) {
                queue.clear();
            }
            if (worker == null) stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null) {
            ArrayList<String> u = intent.getStringArrayListExtra(EXTRA_URIS);
            ArrayList<String> t = intent.getStringArrayListExtra(EXTRA_TITLES);
            if (u != null) {
                synchronized (queue) {
                    for (int k = 0; k < u.size(); k++)
                        queue.add(new Job(u.get(k), t != null && k < t.size() ? t.get(k) : "video"));
                }
            }
        }
        if (worker == null) {
            cancel = false;
            worker = new Thread(this::run, "descargas");
            worker.start();
        }
        return START_NOT_STICKY;
    }

    private void run() {
        while (true) {
            Job j;
            synchronized (queue) {
                j = queue.poll();
            }
            if (j == null || cancel) break;
            try {
                download(j);
                done++;
            } catch (Exception e) {
                if (!cancel) failed++;
            }
        }
        final String msg = cancel ? "Descarga cancelada"
                : failed == 0 ? (done == 1 ? "Vídeo descargado en Películas/Vídeo" : done + " vídeos descargados en Películas/Vídeo")
                : done + " descargados, " + failed + " con error";
        main.post(() -> {
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            worker = null;
            stopForeground(STOP_FOREGROUND_REMOVE);
            if (!cancel) nm.notify(NID + 1, build(msg, "", 0, 0, false));
            stopSelf();
        });
    }

    private void download(Job j) throws Exception {
        String name = fileName(j);
        ContentResolver cr = getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
        cv.put(MediaStore.Video.Media.MIME_TYPE, SmbProxy.mime(name));
        cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Vídeo");
        cv.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri dest = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
        if (dest == null) throw new java.io.IOException("No se pudo crear el archivo");
        boolean ok = false;
        InputStream in = null;
        HttpURLConnection http = null;
        try {
            long total;
            if (j.uri.startsWith("smb://")) {
                SmbFile f = new SmbFile(j.uri, Smb.contextFor(this, j.uri));
                total = f.length();
                in = f.getInputStream();
            } else {
                http = (HttpURLConnection) new URL(j.uri).openConnection();
                http.setConnectTimeout(8000);
                http.setReadTimeout(20000);
                total = http.getContentLengthLong();
                in = http.getInputStream();
            }
            try (OutputStream out = cr.openOutputStream(dest)) {
                if (out == null) throw new java.io.IOException("Sin salida");
                byte[] buf = new byte[256 * 1024];
                long got = 0, lastUi = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancel) throw new java.io.InterruptedIOException();
                    out.write(buf, 0, n);
                    got += n;
                    long now = System.currentTimeMillis();
                    if (now - lastUi > 800) {
                        lastUi = now;
                        int pending;
                        synchronized (queue) {
                            pending = queue.size();
                        }
                        String sub = Formatter.formatShortFileSize(this, got)
                                + (total > 0 ? " de " + Formatter.formatShortFileSize(this, total) : "")
                                + (pending > 0 ? "  ·  " + pending + " en cola" : "");
                        int pct = total > 0 ? (int) (got * 100 / total) : 0;
                        nm.notify(NID, build(j.title, sub, 100, pct, total <= 0));
                    }
                }
            }
            ContentValues fin = new ContentValues();
            fin.put(MediaStore.Video.Media.IS_PENDING, 0);
            cr.update(dest, fin, null, null);
            ok = true;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            if (http != null) http.disconnect();
            if (!ok) {
                try {
                    cr.delete(dest, null, null);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String fileName(Job j) {
        String n = j.uri;
        int q = n.indexOf('?');
        if (q >= 0) n = n.substring(0, q);
        if (n.endsWith("/")) n = n.substring(0, n.length() - 1);
        n = Uri.decode(n.substring(n.lastIndexOf('/') + 1));
        if (!n.contains(".") || n.length() > 120) {
            String t = j.title.replaceAll("[\\\\/:*?\"<>|]", "_");
            if (!t.matches(".*\\.[A-Za-z0-9]{2,4}$")) t += ".mp4";
            n = t;
        }
        return n;
    }

    private Notification build(String title, String text, int max, int prog, boolean indeterminate) {
        Notification.Builder b = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true);
        if (max > 0 || indeterminate) {
            if (worker != null || indeterminate) b.setProgress(max, prog, indeterminate);
            b.setOngoing(true);
            Intent c = new Intent(this, DownloadService.class).setAction(ACTION_CANCEL);
            PendingIntent pi = PendingIntent.getService(this, 1, c, PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(null, "Cancelar", pi).build());
        }
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
