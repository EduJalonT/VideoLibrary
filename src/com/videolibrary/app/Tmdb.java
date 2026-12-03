package com.videolibrary.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pósters y sinopsis de TMDb con la clave del propio usuario (v3 «api_key» o token v4).
 * Solo se consulta si hay clave; los resultados (también los «no encontrado») se guardan para no repetir.
 */
final class Tmdb {
    static final class Info {
        String poster, overview, name;
        double rating;
    }

    private static final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("tmdb", Context.MODE_PRIVATE);
    }

    private static String cacheKey(String title, int year, boolean tv) {
        return (tv ? "tv:" : "mv:") + title.toLowerCase(Locale.ROOT).trim() + ":" + (tv ? 0 : year);
    }

    /** Resultado ya guardado, o null si no se ha buscado (o no se encontró). */
    static Info cached(Context c, String title, int year, boolean tv) {
        String s = sp(c).getString(cacheKey(title, year, tv), null);
        if (s == null || s.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(s);
            Info i = new Info();
            i.poster = o.optString("p", null);
            i.overview = o.optString("o", "");
            i.name = o.optString("n", "");
            i.rating = o.optDouble("r", 0);
            return i;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean known(Context c, String title, int year, boolean tv) {
        return sp(c).contains(cacheKey(title, year, tv));
    }

    static void clear(Context c) {
        sp(c).edit().clear().apply();
    }

    /** Busca en TMDb (bloqueante, llamar fuera del hilo principal). Devuelve true si añadió algo nuevo. */
    static boolean lookup(Context c, String key, String title, int year, boolean tv) {
        String ck = cacheKey(title, year, tv);
        if (key.isEmpty() || sp(c).contains(ck) || !inFlight.add(ck)) return false;
        try {
            String url = "https://api.themoviedb.org/3/search/" + (tv ? "tv" : "movie")
                    + "?language=es-ES&include_adult=false&query=" + Uri.encode(title)
                    + (!tv && year > 0 ? "&year=" + year : "");
            boolean bearer = key.length() > 60;
            if (!bearer) url += "&api_key=" + Uri.encode(key);
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(6000);
            h.setReadTimeout(8000);
            h.setRequestProperty("Accept", "application/json");
            if (bearer) h.setRequestProperty("Authorization", "Bearer " + key);
            int code = h.getResponseCode();
            if (code == 401) return false; // clave mala: no se guarda para reintentar con otra
            if (code != 200) return false;
            JSONObject root;
            try (InputStream in = h.getInputStream()) {
                root = new JSONObject(read(in));
            } finally {
                h.disconnect();
            }
            JSONArray res = root.optJSONArray("results");
            String val = "";
            if (res != null && res.length() > 0) {
                JSONObject r = res.getJSONObject(0);
                JSONObject o = new JSONObject();
                String p = r.optString("poster_path", "");
                if (!p.isEmpty() && !"null".equals(p)) o.put("p", "https://image.tmdb.org/t/p/w342" + p);
                o.put("o", r.optString("overview", ""));
                o.put("n", r.optString(tv ? "name" : "title", title));
                o.put("r", r.optDouble("vote_average", 0));
                val = o.toString();
            }
            sp(c).edit().putString(ck, val).apply();
            return !val.isEmpty();
        } catch (Exception e) {
            return false;
        } finally {
            inFlight.remove(ck);
        }
    }

    private static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toString("UTF-8");
    }
}
