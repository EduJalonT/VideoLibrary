package com.videolibrary.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** Ajustes de la app. */
final class Prefs {
    static final int PLAYER_BUILTIN = 0, PLAYER_SAMSUNG = 1;
    static final int RESUME_AUTO = 0, RESUME_ASK = 1, RESUME_NEVER = 2;

    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("prefs", Context.MODE_PRIVATE);
    }

    SharedPreferences raw() {
        return sp;
    }

    int player() { return sp.getInt("player", PLAYER_BUILTIN); }
    int resumeMode() { return sp.getInt("resume", RESUME_AUTO); }
    boolean continuous() { return sp.getBoolean("continuous", true); }
    boolean autoRotate() { return sp.getBoolean("autoRotate", true); }
    boolean autoPip() { return sp.getBoolean("autoPip", true); }
    boolean autoSubs() { return sp.getBoolean("autoSubs", true); }
    int subSize() { return sp.getInt("subSize", 1); } // 0 pequeño, 1 normal, 2 grande
    int recentDays() { return sp.getInt("recentDays", 30); }
    boolean showHidden() { return sp.getBoolean("showHidden", false); }
    int seekSeconds() { return sp.getInt("seekSeconds", 10); }
    /** Seguir oyendo el vídeo al salir de la app o con la pantalla apagada. */
    boolean backgroundAudio() { return sp.getBoolean("backgroundAudio", true); }
    String tmdbKey() { return sp.getString("tmdbKey", "").trim(); }
    boolean posters() { return sp.getBoolean("posters", true); }

    /** Carpetas (bucket id de MediaStore) protegidas con huella. */
    Set<String> lockedFolders() { return new HashSet<>(sp.getStringSet("lockedFolders", new HashSet<>())); }

    void setFolderLocked(String bucketId, boolean locked) {
        Set<String> s = lockedFolders();
        if (locked) s.add(bucketId);
        else s.remove(bucketId);
        sp.edit().putStringSet("lockedFolders", s).apply();
    }

    void put(String k, int v) { sp.edit().putInt(k, v).apply(); }
    void put(String k, boolean v) { sp.edit().putBoolean(k, v).apply(); }
    void put(String k, String v) { sp.edit().putString(k, v).apply(); }
}
