package com.videolibrary.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jcifs.CIFSContext;

/**
 * Bibliotecas del NAS al estilo Plex: carpetas SMB marcadas como «Películas» o «Series» que se recorren en
 * segundo plano. Lo encontrado se guarda en la base de datos y se mezcla con los vídeos del teléfono.
 */
final class NasLibrary {

    /** Cada cuánto se vuelve a escanear al abrir la app. */
    static final long RESCAN_MS = 6L * 60 * 60 * 1000;
    private static final int MAX_DEPTH = 8;
    private static final long MIN_SIZE = 20L * 1024 * 1024;     // descarta tráileres y muestras pequeñas
    private static final long SAMPLE_SIZE = 400L * 1024 * 1024;

    private static final Set<String> SKIP_DIRS = new HashSet<>(java.util.Arrays.asList(
            "sample", "samples", "extras", "extra", "featurettes", "trailers", "trailer", "behind the scenes",
            "deleted scenes", "interviews", "scenes", "shorts", "subs", "subtitles", "subtitulos", "subtítulos",
            "@eadir", "#recycle", "#snapshot", "$recycle.bin", "lost+found", "system volume information"));

    private static final Pattern MOVIE_DIR = Pattern.compile(
            "(?i)^(pel[ií]culas?|peliculas?|movies?|films?|cine|cinema)( .*)?$");
    private static final Pattern SERIES_DIR = Pattern.compile(
            "(?i)^(series?|tv|tv ?shows?|shows?|television|televisi[oó]n)( .*)?$");

    private static final ExecutorService pool = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Set<Long> scanning = java.util.Collections.synchronizedSet(new HashSet<>());

    /** Se avisa (en el hilo principal) cuando cambia el índice: la biblioteca y Ajustes se recargan. */
    static final List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Un vídeo del NAS ya clasificado. */
    static final class Media {
        Db.NasItem item;
        NameParser.Info info;
        String libName;
        boolean offline;
    }

    static final class Suggestion {
        String url, label;
        int kind;
    }

    // ------------------------------------------------------------------ lectura y clasificación

    /** Carga el índice guardado y clasifica cada vídeo (sin red). */
    static List<Media> load(Context c) {
        Db db = Db.get(c);
        Map<Long, Db.NasLib> libs = new HashMap<>();
        for (Db.NasLib l : db.nasLibs()) libs.put(l.id, l);
        List<Media> out = new ArrayList<>();
        if (libs.isEmpty()) return out;
        for (Db.NasItem it : db.nasItems()) {
            Db.NasLib l = libs.get(it.libId);
            if (l == null) continue;
            Media m = new Media();
            m.item = it;
            m.info = classify(it.name, it.rel, l.kind);
            m.libName = l.name;
            m.offline = l.error != null;
            out.add(m);
        }
        return out;
    }

    static NameParser.Info classify(String name, String rel, int libKind) {
        return NameParser.parseNas(name, rel, libKind);
    }

    // ------------------------------------------------------------------ escaneo

    static boolean isScanning() {
        return !scanning.isEmpty();
    }

    /** Escanea en segundo plano las bibliotecas no escaneadas en las últimas horas (o todas si force). */
    static void scanStale(Context c, boolean force) {
        final Context app = c.getApplicationContext();
        pool.execute(() -> {
            boolean changed = false;
            for (Db.NasLib l : Db.get(app).nasLibs()) {
                if (!force && System.currentTimeMillis() - l.lastScan < RESCAN_MS) continue;
                scan(app, l);
                changed = true;
            }
            if (changed) notifyChanged();
        });
    }

    /** Escanea una biblioteca y luego llama a done(error o null) en el hilo principal. */
    static void scanOne(Context c, long libId, final Callback done) {
        final Context app = c.getApplicationContext();
        pool.execute(() -> {
            String err = "No encontrada";
            for (Db.NasLib l : Db.get(app).nasLibs()) if (l.id == libId) err = scan(app, l);
            final String e = err;
            notifyChanged();
            if (done != null) main.post(() -> done.onDone(e));
        });
    }

    interface Callback {
        void onDone(String error);
    }

    private static void notifyChanged() {
        main.post(() -> {
            for (Runnable r : listeners) r.run();
        });
    }

    /** Devuelve null si fue bien o el motivo del error (el índice anterior se conserva). */
    private static String scan(Context app, Db.NasLib l) {
        scanning.add(l.id);
        try {
            CIFSContext ctx = Smb.contextFor(app, l.url);
            List<Db.NasItem> items = new ArrayList<>();
            walk(ctx, l.url, "", 0, items, l.id);
            Db.get(app).replaceNasItems(l.id, items);
            return null;
        } catch (Smb.AuthRequired e) {
            String m = "El NAS pide usuario y contraseña";
            Db.get(app).setNasError(l.id, m);
            return m;
        } catch (Exception e) {
            String m = "Sin conexión con el NAS";
            Db.get(app).setNasError(l.id, m);
            return m;
        } finally {
            scanning.remove(l.id);
        }
    }

    private static void walk(CIFSContext ctx, String url, String rel, int depth, List<Db.NasItem> out, long libId)
            throws Exception {
        List<Smb.Item> list;
        try {
            list = Smb.list(ctx, url);
        } catch (Smb.AuthRequired e) {
            if (depth == 0) throw e;
            return; // una subcarpeta sin permiso no estropea el resto
        } catch (Exception e) {
            if (depth == 0) throw e;
            return;
        }
        for (Smb.Item it : list) {
            String low = it.name.toLowerCase(Locale.ROOT);
            if (low.startsWith(".") || low.startsWith("@") || low.startsWith("#")) continue;
            if (it.dir) {
                if (depth >= MAX_DEPTH || SKIP_DIRS.contains(low)) continue;
                walk(ctx, it.url, rel.isEmpty() ? it.name : rel + "/" + it.name, depth + 1, out, libId);
            } else {
                int dot = it.name.lastIndexOf('.');
                String ext = dot > 0 ? it.name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
                if (!MainActivity.VIDEO_EXT.contains(ext)) continue;
                if (it.size > 0 && it.size < MIN_SIZE) continue;
                if (low.contains("sample") && it.size < SAMPLE_SIZE) continue;
                Db.NasItem n = new Db.NasItem();
                n.url = it.url;
                n.libId = libId;
                n.name = it.name;
                n.rel = rel;
                n.size = it.size;
                n.date = it.date;
                out.add(n);
            }
        }
    }

    // ------------------------------------------------------------------ añadir, sugerir

    /** Nombre legible de una carpeta SMB: «Películas (NAS)». */
    static String label(String url) {
        String rest = url.substring("smb://".length());
        if (rest.endsWith("/")) rest = rest.substring(0, rest.length() - 1);
        String[] p = rest.split("/");
        String last = p[p.length - 1];
        return p.length > 1 ? last + " (" + p[0] + ")" : last;
    }

    /** Añade una carpeta como biblioteca y la escanea, con avisos al usuario. */
    static void add(final Activity a, final String url, final String name, final int kind) {
        final Context app = a.getApplicationContext();
        pool.execute(() -> {
            final long id = Db.get(app).addNasLib(url, name, kind);
            notifyChanged();
            main.post(() -> {
                Toast.makeText(app, "Escaneando «" + name + "»… puede tardar unos minutos",
                        Toast.LENGTH_LONG).show();
                scanOne(app, id, err -> {
                    int n = 0;
                    for (Db.NasLib l : Db.get(app).nasLibs()) if (l.id == id) n = l.count;
                    Toast.makeText(app, err != null ? "«" + name + "»: " + err
                            : "«" + name + "»: " + n + (n == 1 ? " vídeo" : " vídeos") + " en "
                            + (kind == NameParser.MOVIE ? "Películas" : "Series"), Toast.LENGTH_LONG).show();
                });
            });
        });
    }

    /** Pregunta si la carpeta va a Películas o Series (o la quita si ya es biblioteca). */
    static void askAdd(final Activity a, final String url, final String title) {
        final Context app = a.getApplicationContext();
        pool.execute(() -> {
            Db.NasLib found = null;
            for (Db.NasLib l : Db.get(app).nasLibs()) if (l.url.equals(url)) found = l;
            final Db.NasLib cur = found;
            main.post(() -> {
                if (a.isFinishing()) return;
                List<String> opts = new ArrayList<>();
                opts.add(cur != null && cur.kind == NameParser.MOVIE ? "Re-escanear (está en Películas)"
                        : "Añadir a Películas");
                opts.add(cur != null && cur.kind == NameParser.EPISODE ? "Re-escanear (está en Series)"
                        : "Añadir a Series");
                if (cur != null) opts.add("Quitar de la biblioteca");
                new AlertDialog.Builder(a).setTitle(title)
                        .setItems(opts.toArray(new String[0]), (d, w) -> {
                            if (w == 2) remove(a, cur);
                            else add(a, url, cur != null ? cur.name : label(url),
                                    w == 0 ? NameParser.MOVIE : NameParser.EPISODE);
                        }).show();
            });
        });
    }

    static void remove(final Activity a, final Db.NasLib l) {
        new AlertDialog.Builder(a).setTitle("¿Quitar «" + l.name + "»?")
                .setMessage("Sus vídeos dejan de aparecer en Películas y Series. No se borra nada del NAS.")
                .setPositiveButton("Quitar", (d, w) -> pool.execute(() -> {
                    Db.get(a).deleteNasLib(l.id);
                    notifyChanged();
                }))
                .setNegativeButton("Cancelar", null).show();
    }

    /**
     * Busca en los equipos guardados carpetas con nombre de biblioteca (Películas, Movies, Series, TV…) en los
     * primeros niveles de cada recurso compartido, y deja que el usuario marque cuáles añadir.
     */
    @SuppressWarnings("deprecation")
    static void find(final Activity a) {
        final Context app = a.getApplicationContext();
        final ProgressDialog pd = new ProgressDialog(a);
        pd.setMessage("Buscando carpetas de películas y series en tus equipos…");
        pd.setCancelable(false);
        pd.show();
        pool.execute(() -> {
            List<Suggestion> found = new ArrayList<>();
            int servers = 0;
            Set<String> have = new HashSet<>();
            for (Db.NasLib l : Db.get(app).nasLibs()) have.add(l.url.toLowerCase(Locale.ROOT));
            for (Db.SmbServer s : Db.get(app).smbServers()) {
                servers++;
                try {
                    CIFSContext ctx = Smb.context(s);
                    for (Smb.Item share : Smb.list(ctx, s.rootUrl())) {
                        if (!share.dir) continue;
                        suggest(ctx, share, 0, found, have);
                    }
                } catch (Exception ignored) {
                }
            }
            final int nServers = servers;
            main.post(() -> {
                try {
                    pd.dismiss();
                } catch (Exception ignored) {
                }
                if (a.isFinishing()) return;
                if (nServers == 0) {
                    new AlertDialog.Builder(a).setTitle("Buscar bibliotecas en el NAS")
                            .setMessage("Primero añade tu NAS en Red local (SMB). Después vuelve a buscar.")
                            .setPositiveButton("Aceptar", null).show();
                    return;
                }
                if (found.isEmpty()) {
                    new AlertDialog.Builder(a).setTitle("No se encontraron carpetas")
                            .setMessage("No hay carpetas llamadas Películas, Movies, Series o TV en los primeros "
                                    + "niveles de tus equipos (o ya están añadidas). Puedes añadir cualquier carpeta "
                                    + "a mano: en Red local (SMB), mantenla pulsada.")
                            .setPositiveButton("Aceptar", null).show();
                    return;
                }
                String[] labels = new String[found.size()];
                final boolean[] checked = new boolean[found.size()];
                for (int i = 0; i < found.size(); i++) {
                    Suggestion sg = found.get(i);
                    labels[i] = (sg.kind == NameParser.MOVIE ? "Películas: " : "Series: ") + sg.label;
                    checked[i] = true;
                }
                new AlertDialog.Builder(a).setTitle("Carpetas encontradas")
                        .setMultiChoiceItems(labels, checked, (d, w, on) -> checked[w] = on)
                        .setPositiveButton("Añadir", (d, w) -> {
                            for (int i = 0; i < found.size(); i++) {
                                if (!checked[i]) continue;
                                Suggestion sg = found.get(i);
                                add(a, sg.url, label(sg.url), sg.kind);
                            }
                        })
                        .setNegativeButton("Cancelar", null).show();
            });
        });
    }

    private static void suggest(CIFSContext ctx, Smb.Item dir, int depth, List<Suggestion> out, Set<String> have) {
        String n = dir.name.trim();
        int kind = MOVIE_DIR.matcher(n).matches() ? NameParser.MOVIE
                : SERIES_DIR.matcher(n).matches() ? NameParser.EPISODE : 0;
        if (kind != 0) {
            if (!have.contains(dir.url.toLowerCase(Locale.ROOT))) {
                Suggestion s = new Suggestion();
                s.url = dir.url;
                s.kind = kind;
                s.label = dir.url.substring("smb://".length(), dir.url.length() - 1);
                out.add(s);
            }
            return; // no se busca dentro de una biblioteca
        }
        if (depth >= 2) return;
        try {
            for (Smb.Item it : Smb.list(ctx, dir.url)) {
                String low = it.name.toLowerCase(Locale.ROOT);
                if (!it.dir || low.startsWith(".") || low.startsWith("@") || low.startsWith("#")
                        || SKIP_DIRS.contains(low)) continue;
                suggest(ctx, it, depth + 1, out, have);
            }
        } catch (Exception ignored) {
        }
    }
}
