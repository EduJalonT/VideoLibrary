package com.videolibrary.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Actualizaciones desde las releases de GitHub. Consulta la última release pública, compara su
 * etiqueta (v8.0, v8.1…) con la versión instalada y, si es más nueva, descarga el APK y lo instala
 * con PackageInstaller. Android solo acepta la actualización si el APK está firmado con la misma
 * clave que la app instalada.
 */
final class Updater {

    static final String REPO = "EduJalonT/VideoLibrary";
    static final String PAGE = "https://github.com/" + REPO + "/releases";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final long DAY = 24L * 60 * 60 * 1000;

    static final class Release {
        String tag, name, notes, apkUrl, apkName;
        long apkSize;
    }

    private Updater() {
    }

    // ------------------------------------------------------------ comprobación

    /** Comprobación silenciosa al abrir la app: como mucho una vez al día y solo avisa si hay novedad. */
    static void autoCheck(Activity a) {
        Prefs p = new Prefs(a);
        if (!p.raw().getBoolean("autoUpdate", true)) return;
        long last = p.raw().getLong("updLastCheck", 0);
        if (System.currentTimeMillis() - last < DAY) return;
        check(a, true);
    }

    /** Busca la última release. Con {@code silent} no muestra nada si no hay novedades o falla. */
    static void check(final Activity a, final boolean silent) {
        final Handler h = new Handler(Looper.getMainLooper());
        if (!silent) Toast.makeText(a, "Buscando actualizaciones…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            Release r = null;
            String err = null;
            try {
                r = fetchLatest();
                new Prefs(a).raw().edit().putLong("updLastCheck", System.currentTimeMillis()).apply();
            } catch (Exception e) {
                err = e.getMessage();
            }
            final Release rel = r;
            final String error = err;
            h.post(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                String cur = currentVersion(a);
                if (rel == null) {
                    if (!silent) toast(a, "No se pudo comprobar: " + error);
                } else if (!isNewer(rel.tag, cur)) {
                    if (!silent) toast(a, "Ya tienes la última versión (" + cur + ")");
                } else if (silent && rel.tag.equals(new Prefs(a).raw().getString("updSkip", ""))) {
                    // el usuario pidió no volver a avisar de esta versión
                } else {
                    offer(a, rel, cur, silent);
                }
            });
        }, "updater").start();
    }

    private static void offer(final Activity a, final Release r, String cur, boolean silent) {
        String size = r.apkSize > 0 ? " · " + android.text.format.Formatter.formatShortFileSize(a, r.apkSize) : "";
        String notes = plainText(r.notes);
        if (notes.length() > 1500) notes = notes.substring(0, 1500) + "…";
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle("Vídeo " + clean(r.tag) + " disponible")
                .setMessage("Tienes la " + cur + size + ".\n\n" + (notes.isEmpty() ? "" : notes))
                .setPositiveButton("Actualizar", (d, w) -> install(a, r))
                .setNegativeButton("Ahora no", null);
        if (silent) b.setNeutralButton("Omitir esta versión",
                (d, w) -> new Prefs(a).put("updSkip", r.tag));
        b.show();
    }

    /** Notas de la release en texto limpio: sin #, **, *, `, enlaces Markdown ni saltos de línea de ajuste. */
    static String plainText(String md) {
        if (md == null) return "";
        StringBuilder out = new StringBuilder();
        String[] lines = md.replace("\r", "").split("\n");
        for (String line : lines) {
            String l = line.trim();
            if (l.isEmpty()) {
                if (out.length() > 0 && !out.toString().endsWith("\n\n")) out.append(out.toString().endsWith("\n") ? "\n" : "\n\n");
                continue;
            }
            boolean heading = l.startsWith("#");
            boolean bullet = l.startsWith("- ") || l.startsWith("* ");
            l = l.replaceFirst("^#+\\s*", "").replaceFirst("^[-*]\\s+", "");
            l = l.replaceAll("\\[([^\\]]+)]\\([^)]*\\)", "$1")   // [texto](url) → texto
                    .replace("**", "").replace("__", "").replace("`", "")
                    .replaceAll("(^|\\s)\\*([^*]+)\\*", "$1$2");
            if (heading || bullet) {
                if (out.length() > 0 && !out.toString().endsWith("\n")) out.append('\n');
                out.append(bullet ? "• " : "").append(l).append('\n');
            } else {
                // línea de párrafo: se une con la anterior si esta no acabó en salto
                if (out.length() > 0 && !out.toString().endsWith("\n")) out.append(' ');
                out.append(l);
            }
        }
        return out.toString().trim();
    }

    static Release fetchLatest() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "Video-Android");
        try {
            int code = c.getResponseCode();
            if (code == 404) throw new Exception("todavía no hay versiones publicadas");
            if (code != 200) throw new Exception("GitHub respondió " + code);
            JSONObject o = new JSONObject(readAll(c.getInputStream()));
            Release r = new Release();
            r.tag = o.optString("tag_name", "");
            r.name = o.optString("name", r.tag);
            r.notes = o.optString("body", "");
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject as = assets.getJSONObject(i);
                    String n = as.optString("name", "");
                    if (n.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
                        r.apkName = n;
                        r.apkUrl = as.optString("browser_download_url", null);
                        r.apkSize = as.optLong("size", 0);
                        break;
                    }
                }
            }
            if (r.tag.isEmpty()) throw new Exception("release sin versión");
            return r;
        } finally {
            c.disconnect();
        }
    }

    static String currentVersion(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** true si la etiqueta remota (v8.1, 8.1.2…) es mayor que la versión local. */
    static boolean isNewer(String remote, String local) {
        int[] r = parse(remote), l = parse(local);
        for (int i = 0; i < Math.max(r.length, l.length); i++) {
            int x = i < r.length ? r[i] : 0, y = i < l.length ? l[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] parse(String v) {
        String[] parts = clean(v).split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String digits = parts[i].replaceAll("[^0-9].*$", "");
            try {
                out[i] = digits.isEmpty() ? 0 : Integer.parseInt(digits);
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static String clean(String v) {
        return v == null ? "" : v.trim().replaceFirst("^[vV]", "");
    }

    // ------------------------------------------------------------ instalación

    /** Actualización a la espera de que el usuario conceda el permiso de instalar apps. */
    private static Release pending;

    /** Llamar en onResume: si el usuario vuelve del ajuste con el permiso concedido, sigue sola. */
    static void resumePending(Activity a) {
        Release r = pending;
        if (r == null) return;
        pending = null;
        if (a.getPackageManager().canRequestPackageInstalls()) install(a, r);
    }

    static void install(final Activity a, final Release r) {
        if (r.apkUrl == null) {
            new AlertDialog.Builder(a).setTitle("Sin APK")
                    .setMessage("Esta versión no trae un APK adjunto. Puedes verla en GitHub.")
                    .setPositiveButton("Abrir GitHub", (d, w) -> openPage(a))
                    .setNegativeButton("Cerrar", null).show();
            return;
        }
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a).setTitle("Permitir actualizaciones")
                    .setMessage("Para instalar la versión nueva, Android tiene que permitir que Vídeo instale apps. "
                            + "Activa el interruptor («Conceder permiso» o «Permitir de esta fuente») y vuelve: "
                            + "la actualización seguirá sola.")
                    .setPositiveButton("Abrir ajustes", (d, w) -> {
                        pending = r;
                        try {
                            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName())));
                        } catch (Exception e) {
                            toast(a, "No se pudo abrir el ajuste");
                        }
                    })
                    .setNegativeButton("Cancelar", null).show();
            return;
        }

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * a.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        final ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setIndeterminate(r.apkSize <= 0);
        final TextView status = new TextView(a);
        status.setText("Descargando…");
        status.setPadding(0, pad / 3, 0, 0);
        box.addView(bar);
        box.addView(status);
        final boolean[] cancelled = {false};
        final AlertDialog dlg = new AlertDialog.Builder(a).setTitle("Actualizando a " + clean(r.tag))
                .setView(box).setCancelable(false)
                .setNegativeButton("Cancelar", (d, w) -> cancelled[0] = true).show();

        final Handler h = new Handler(Looper.getMainLooper());
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            PackageInstaller pi = app.getPackageManager().getPackageInstaller();
            int sid = -1;
            String err = null;
            try {
                PackageInstaller.SessionParams sp =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(app.getPackageName());
                if (r.apkSize > 0) sp.setSize(r.apkSize);
                sid = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(sid)) {
                    HttpURLConnection c = (HttpURLConnection) new URL(r.apkUrl).openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    c.setRequestProperty("User-Agent", "Video-Android");
                    c.setInstanceFollowRedirects(true);
                    try {
                        if (c.getResponseCode() != 200) throw new Exception("descarga: HTTP " + c.getResponseCode());
                        long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : r.apkSize;
                        try (InputStream in = c.getInputStream();
                             OutputStream out = s.openWrite("base.apk", 0, total > 0 ? total : -1)) {
                            byte[] buf = new byte[65536];
                            long done = 0;
                            long lastUi = 0;
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                if (cancelled[0]) throw new InterruptedException();
                                out.write(buf, 0, n);
                                done += n;
                                long now = System.currentTimeMillis();
                                if (now - lastUi > 150) {
                                    lastUi = now;
                                    final long d = done, t = total;
                                    h.post(() -> {
                                        if (t > 0) {
                                            bar.setIndeterminate(false);
                                            bar.setProgress((int) (d * 1000 / t));
                                        }
                                        status.setText(android.text.format.Formatter.formatShortFileSize(app, d)
                                                + (t > 0 ? " de " + android.text.format.Formatter.formatShortFileSize(app, t) : ""));
                                    });
                                }
                            }
                            s.fsync(out);
                        }
                    } finally {
                        c.disconnect();
                    }
                    h.post(() -> {
                        bar.setIndeterminate(true);
                        status.setText("Instalando…");
                    });
                    Intent cb = new Intent(app, UpdateReceiver.class);
                    PendingIntent pend = PendingIntent.getBroadcast(app, sid, cb,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                    s.commit(pend.getIntentSender());
                }
            } catch (InterruptedException e) {
                err = "";
            } catch (Exception e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            if (err != null && sid >= 0) {
                try {
                    pi.abandonSession(sid);
                } catch (Exception ignored) {
                }
            }
            final String error = err;
            h.post(() -> {
                try {
                    dlg.dismiss();
                } catch (Exception ignored) {
                }
                if (error != null && !error.isEmpty()) toast(app, "No se pudo actualizar: " + error);
            });
        }, "updater-install").start();
    }

    static void openPage(Context c) {
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = i.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }

    private static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_LONG).show();
    }
}
