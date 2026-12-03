package com.videolibrary.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Ajustes con tarjetas agrupadas (Material 3 Expressive). */
public class SettingsActivity extends Activity {

    private Prefs prefs;
    private LinearLayout list;
    private TextView allFilesSummary;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);
        prefs = new Prefs(this);

        final ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(getColor(R.color.bg));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        setContentView(scroll);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.ic_arrow_back);
        back.setImageTintList(ColorStateList.valueOf(getColor(R.color.on_surface)));
        back.setBackgroundResource(R.drawable.bg_icon_btn);
        back.setContentDescription("Atrás");
        back.setOnClickListener(v -> finish());
        head.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = new TextView(this);
        title.setText("Ajustes");
        title.setTextSize(34);
        title.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, 800, false));
        title.setTextColor(getColor(R.color.on_surface));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = dp(16);
        head.addView(title, tlp);
        list.addView(head);

        group("Reproducción");
        choice("Reproductor", new String[]{"Integrado (recomendado)", "Reproductor de vídeo de Samsung"},
                "player", Prefs.PLAYER_BUILTIN, null);
        choice("Reanudar vídeos", new String[]{"Automáticamente", "Preguntar", "Nunca"}, "resume",
                Prefs.RESUME_AUTO, null);
        toggle("Reproducción continua", "Pasa al siguiente vídeo de la lista al terminar", "continuous", true);
        toggle("Girar según el vídeo", "Horizontal o vertical según la forma del vídeo", "autoRotate", true);
        toggle("Ventana flotante al salir", "Sigue viendo en una ventana pequeña al pulsar Inicio", "autoPip", true);
        toggle("Seguir oyendo en segundo plano",
                "Al salir o apagar la pantalla el audio continúa, con controles en la notificación", "backgroundAudio", true);
        choice("Salto al tocar dos veces", new String[]{"5 segundos", "10 segundos", "15 segundos", "30 segundos"},
                "seekSeconds", 10, new int[]{5, 10, 15, 30});

        group("Subtítulos");
        toggle("Cargar subtítulos automáticamente",
                "Usa el archivo .srt con el mismo nombre que el vídeo (requiere acceso a todos los archivos)",
                "autoSubs", true);
        choice("Tamaño del texto", new String[]{"Pequeño", "Normal", "Grande"}, "subSize", 1, null);

        group("Biblioteca");
        choice("«Recién añadido» incluye", new String[]{"Últimos 7 días", "Últimos 30 días", "Últimos 90 días"},
                "recentDays", 30, new int[]{7, 30, 90});
        toggle("Mostrar archivos ocultos", "En el explorador de almacenamiento", "showHidden", false);
        allFilesSummary = action("Acceso a todos los archivos", "", v -> openAllFilesSettings());
        action("Borrar historial de reproducción", "Vacía «Recién visto» y las posiciones guardadas", v ->
                new AlertDialog.Builder(this).setTitle("¿Borrar historial?")
                        .setMessage("Se olvidarán los vídeos vistos y dónde te quedaste.")
                        .setPositiveButton("Borrar", (d, w) -> {
                            Db.get(this).clearHistory();
                            Toast.makeText(this, "Historial borrado", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("Cancelar", null).show());

        group("Bibliotecas del NAS");
        nasCard = currentCard;
        buildNas();
        NasLibrary.listeners.add(nasListener);

        group("Pósters y sinopsis");
        toggle("Mostrar pósters", "En Películas y Series, desde TMDb", "posters", true);
        final TextView[] keySum = new TextView[1];
        keySum[0] = action("Clave de TMDb", keySummary(), v -> editTmdbKey(keySum[0]));

        group("Copia de seguridad");
        action("Exportar copia", "Posiciones, historial, listas, accesos y equipos (sin contraseñas)",
                v -> startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                        .putExtra(Intent.EXTRA_TITLE, "video-copia-" + new java.text.SimpleDateFormat("yyyyMMdd",
                                java.util.Locale.ROOT).format(new java.util.Date()) + ".json"), REQ_EXPORT));
        action("Restaurar copia", "Añade lo guardado en un archivo de copia",
                v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT));

        String ver = Updater.currentVersion(this);
        group("Actualizaciones");
        toggle("Buscar al abrir la app", "Una vez al día, en las versiones publicadas en GitHub", "autoUpdate", true);
        action("Buscar actualizaciones", "Tienes la versión " + ver, v -> Updater.check(this, false));

        group("Acerca de");
        action("Vídeo " + ver, getPackageName(), null);
        action("Proyecto en GitHub", "github.com/" + Updater.REPO, v -> Updater.openPage(this));

        scroll.setOnApplyWindowInsetsListener((v, ins) -> {
            Insets b = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            // En tablet el contenido se centra con un ancho cómodo de lectura (máx. 720 dp)
            int avail = v.getWidth() - b.left - b.right;
            int extra = Math.max(0, (avail - dp(720)) / 2);
            list.setPadding(dp(16) + b.left + extra, b.top + dp(12), dp(16) + b.right + extra, b.bottom + dp(24));
            return WindowInsets.CONSUMED;
        });
        scroll.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
            if (r - l != or - ol) v.post(v::requestApplyInsets);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (allFilesSummary != null) {
            allFilesSummary.setText(Environment.isExternalStorageManager()
                    ? "Concedido · explorador y subtítulos automáticos activos"
                    : "No concedido · toca para permitirlo");
        }
        Updater.resumePending(this);
    }

    @Override
    protected void onDestroy() {
        NasLibrary.listeners.remove(nasListener);
        super.onDestroy();
    }

    // ------------------------------------------------------------ bibliotecas del NAS

    private LinearLayout nasCard;
    private final Runnable nasListener = this::buildNas;

    /** Rellena la tarjeta con las carpetas del NAS (se lee la base de datos en segundo plano). */
    private void buildNas() {
        final android.os.Handler h = new android.os.Handler(getMainLooper());
        new Thread(() -> {
            final java.util.List<Db.NasLib> libs = Db.get(this).nasLibs();
            h.post(() -> {
                if (isFinishing() || nasCard == null) return;
                LinearLayout saved = currentCard;
                currentCard = nasCard;
                nasCard.removeAllViews();
                action("Buscar bibliotecas en el NAS",
                        "Encuentra carpetas como Películas, Movies, Series o TV en tus equipos de Red local",
                        v -> NasLibrary.find(this));
                for (final Db.NasLib l : libs) {
                    action(l.name, nasSummary(l), v -> nasMenu(l));
                }
                if (!libs.isEmpty()) {
                    action("Re-escanear todas", NasLibrary.isScanning() ? "Escaneando…"
                            : "Se hace solo al abrir la app, como mucho cada 6 horas", v -> {
                        NasLibrary.scanStale(this, true);
                        Toast.makeText(this, "Escaneando el NAS…", Toast.LENGTH_SHORT).show();
                    });
                } else {
                    action("Añadir una carpeta a mano", "En Red local (SMB), mantén pulsada una carpeta y elige "
                            + "«Añadir a Películas» o «Añadir a Series»", null);
                }
                currentCard = saved;
            });
        }).start();
    }

    private String nasSummary(Db.NasLib l) {
        String kind = l.kind == NameParser.MOVIE ? "Películas" : "Series";
        if (l.lastScan == 0) return kind + " · escaneando…";
        String when = android.text.format.DateUtils.getRelativeTimeSpanString(l.lastScan,
                System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS).toString();
        String s = kind + " · " + l.count + (l.count == 1 ? " vídeo" : " vídeos") + " · " + when;
        if (l.error != null) s += "\n" + l.error + " (se muestran atenuados)";
        return s;
    }

    private void nasMenu(final Db.NasLib l) {
        final boolean movie = l.kind == NameParser.MOVIE;
        new AlertDialog.Builder(this).setTitle(l.name)
                .setItems(new String[]{"Re-escanear ahora", movie ? "Cambiar a Series" : "Cambiar a Películas",
                        "Quitar de la biblioteca"}, (d, w) -> {
                    if (w == 0) {
                        Toast.makeText(this, "Escaneando «" + l.name + "»…", Toast.LENGTH_SHORT).show();
                        NasLibrary.scanOne(this, l.id, err -> Toast.makeText(this,
                                err != null ? err : "«" + l.name + "» actualizada", Toast.LENGTH_SHORT).show());
                    } else if (w == 1) {
                        NasLibrary.add(this, l.url, l.name, movie ? NameParser.EPISODE : NameParser.MOVIE);
                    } else {
                        NasLibrary.remove(this, l);
                    }
                }).show();
    }

    private static final int REQ_EXPORT = 41, REQ_IMPORT = 42;

    private String keySummary() {
        String k = prefs.tmdbKey();
        return k.isEmpty() ? "Sin clave · los pósters no se buscan. Créala gratis en themoviedb.org"
                : "Configurada (…" + k.substring(Math.max(0, k.length() - 4)) + ")";
    }

    private void editTmdbKey(TextView summary) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setSingleLine(true);
        et.setHint("Clave API (v3) o token de lectura (v4)");
        et.setText(prefs.tmdbKey());
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this).setTitle("Clave de TMDb")
                .setMessage("Con tu clave, la app busca el título de tus películas y series en TMDb para mostrar "
                        + "pósters y sinopsis. Sin clave no se envía nada.")
                .setView(box)
                .setPositiveButton("Guardar", (d, w) -> {
                    prefs.put("tmdbKey", et.getText().toString().trim());
                    Tmdb.clear(this);
                    summary.setText(keySummary());
                })
                .setNeutralButton("Quitar", (d, w) -> {
                    prefs.put("tmdbKey", "");
                    Tmdb.clear(this);
                    summary.setText(keySummary());
                })
                .setNegativeButton("Cancelar", null).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        final android.os.Handler h = new android.os.Handler(getMainLooper());
        new Thread(() -> {
            String msg;
            try {
                if (requestCode == REQ_EXPORT) {
                    org.json.JSONObject root = Db.get(this).exportJson();
                    org.json.JSONObject p = new org.json.JSONObject();
                    for (java.util.Map.Entry<String, ?> e : prefs.raw().getAll().entrySet()) {
                        Object v = e.getValue();
                        if ("tmdbKey".equals(e.getKey())) continue; // la clave no sale del teléfono
                        if (v instanceof java.util.Set) p.put(e.getKey(), new org.json.JSONArray((java.util.Set<?>) v));
                        else p.put(e.getKey(), v);
                    }
                    root.put("prefs", p);
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        out.write(root.toString(1).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                    msg = "Copia exportada";
                } else {
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                    }
                    org.json.JSONObject root = new org.json.JSONObject(b.toString("UTF-8"));
                    int n = Db.get(this).importJson(root);
                    org.json.JSONObject p = root.optJSONObject("prefs");
                    if (p != null) {
                        android.content.SharedPreferences.Editor ed = prefs.raw().edit();
                        java.util.Iterator<String> it = p.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            Object v = p.get(k);
                            if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
                            else if (v instanceof Integer) ed.putInt(k, (Integer) v);
                            else if (v instanceof Long) ed.putLong(k, (Long) v);
                            else if (v instanceof String) ed.putString(k, (String) v);
                            else if (v instanceof org.json.JSONArray) {
                                java.util.Set<String> s = new java.util.HashSet<>();
                                org.json.JSONArray a = (org.json.JSONArray) v;
                                for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
                                ed.putStringSet(k, s);
                            }
                        }
                        ed.apply();
                    }
                    msg = "Copia restaurada (" + n + " elementos añadidos)";
                }
            } catch (Exception e) {
                msg = "No se pudo: " + e.getMessage();
            }
            final String m = msg;
            h.post(() -> {
                Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                if (requestCode == REQ_IMPORT) recreate();
            });
        }).start();
    }

    private void openAllFilesSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    // ------------------------------------------------------------ construcción

    private LinearLayout currentCard;

    private void group(String name) {
        TextView h = new TextView(this);
        h.setText(name);
        h.setTextSize(14);
        h.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, 700, false));
        h.setTextColor(getColor(R.color.primary));
        h.setPadding(dp(20), dp(28), dp(20), dp(10));
        list.addView(h);
        currentCard = new LinearLayout(this);
        currentCard.setOrientation(LinearLayout.VERTICAL);
        currentCard.setBackgroundResource(R.drawable.bg_settings_card);
        currentCard.setClipToOutline(true);
        list.addView(currentCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout row(String title, String summary, TextView[] summaryOut) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(72));
        r.setPadding(dp(20), dp(12), dp(16), dp(12));
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        r.setBackgroundResource(tv.resourceId);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(17);
        t.setTextColor(getColor(R.color.on_surface));
        texts.addView(t);
        TextView s = new TextView(this);
        s.setTextSize(14);
        s.setTextColor(getColor(R.color.on_surface_variant));
        s.setText(summary);
        if (summary == null || summary.isEmpty()) s.setVisibility(View.GONE);
        texts.addView(s);
        if (summaryOut != null) summaryOut[0] = s;
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (currentCard.getChildCount() > 0) {
            View div = new View(this);
            div.setBackgroundColor(getColor(R.color.bg));
            currentCard.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
        }
        currentCard.addView(r);
        return r;
    }

    private void toggle(String title, String summary, final String key, boolean def) {
        LinearLayout r = row(title, summary, null);
        final Switch sw = new Switch(this);
        sw.setChecked(prefs.raw().getBoolean(key, def));
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states,
                new int[]{getColor(R.color.on_primary), getColor(R.color.outline)}));
        sw.setTrackTintList(new ColorStateList(states,
                new int[]{getColor(R.color.primary), getColor(R.color.surface_container_high)}));
        sw.setOnCheckedChangeListener((b, on) -> prefs.put(key, on));
        sw.setClickable(false);
        r.addView(sw);
        r.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
    }

    private void choice(String title, final String[] options, final String key, int def, final int[] values) {
        final TextView[] summary = new TextView[1];
        LinearLayout r = row(title, "", summary);
        final TextView s = summary[0];
        s.setVisibility(View.VISIBLE);
        final Runnable refresh = () -> {
            int cur = prefs.raw().getInt(key, def);
            int idx = indexOf(values, cur, options.length);
            s.setText(options[Math.max(0, idx)]);
        };
        refresh.run();
        r.setOnClickListener(v -> {
            int cur = prefs.raw().getInt(key, def);
            new AlertDialog.Builder(this).setTitle(title)
                    .setSingleChoiceItems(options, indexOf(values, cur, options.length), (d, w) -> {
                        prefs.put(key, values != null ? values[w] : w);
                        refresh.run();
                        d.dismiss();
                    }).setNegativeButton("Cancelar", null).show();
        });
    }

    private static int indexOf(int[] values, int cur, int n) {
        if (values == null) return Math.max(0, Math.min(n - 1, cur));
        for (int i = 0; i < values.length; i++) if (values[i] == cur) return i;
        return 0;
    }

    private TextView action(String title, String summary, View.OnClickListener l) {
        final TextView[] out = new TextView[1];
        LinearLayout r = row(title, summary, out);
        out[0].setVisibility(View.VISIBLE);
        if (l != null) r.setOnClickListener(l);
        else r.setBackground(null);
        return out[0];
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
