package com.videolibrary.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Historial de reproducción, listas y accesos directos de red. */
final class Db extends SQLiteOpenHelper {

    private static Db instance;

    static synchronized Db get(Context c) {
        if (instance == null) instance = new Db(c.getApplicationContext());
        return instance;
    }

    private Db(Context c) {
        super(c, "library.db", null, 3);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE progress (uri TEXT PRIMARY KEY, title TEXT, position INTEGER, duration INTEGER,"
                + " last_played INTEGER, watched INTEGER DEFAULT 0, extra TEXT)");
        db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, created INTEGER)");
        db.execSQL("CREATE TABLE playlist_items (playlist_id INTEGER, uri TEXT, title TEXT, pos INTEGER, extra TEXT)");
        db.execSQL("CREATE TABLE shortcuts (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, kind TEXT,"
                + " location TEXT, object_id TEXT, created INTEGER)");
        createSmb(db);
        createNas(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) createSmb(db);
        if (oldV < 3) createNas(db);
    }

    /** Bibliotecas del NAS (carpetas SMB de películas o series) y el índice de sus vídeos. */
    private static void createNas(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS nas_libs (id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT UNIQUE,"
                + " name TEXT, kind INTEGER, last_scan INTEGER DEFAULT 0, count INTEGER DEFAULT 0, error TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS nas_items (url TEXT PRIMARY KEY, lib_id INTEGER, name TEXT,"
                + " rel TEXT, size INTEGER, date INTEGER)");
    }

    // ------------------------------------------------------------ bibliotecas del NAS

    static final class NasLib {
        long id;
        String url, name, error;
        int kind; // NameParser.MOVIE o NameParser.EPISODE
        long lastScan;
        int count;
    }

    static final class NasItem {
        String url, name, rel;
        long libId, size, date;
    }

    synchronized List<NasLib> nasLibs() {
        List<NasLib> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,url,name,kind,last_scan,count,error FROM nas_libs ORDER BY name COLLATE NOCASE", null)) {
            while (c.moveToNext()) {
                NasLib l = new NasLib();
                l.id = c.getLong(0);
                l.url = c.getString(1);
                l.name = c.getString(2);
                l.kind = c.getInt(3);
                l.lastScan = c.getLong(4);
                l.count = c.getInt(5);
                l.error = c.getString(6);
                out.add(l);
            }
        }
        return out;
    }

    /** Añade una carpeta como biblioteca (o cambia su tipo si ya estaba). Devuelve su id. */
    synchronized long addNasLib(String url, String name, int kind) {
        SQLiteDatabase w = getWritableDatabase();
        try (Cursor c = w.rawQuery("SELECT id FROM nas_libs WHERE url=?", new String[]{url})) {
            if (c.moveToFirst()) {
                long id = c.getLong(0);
                ContentValues cv = new ContentValues();
                cv.put("kind", kind);
                cv.put("name", name);
                w.update("nas_libs", cv, "id=?", new String[]{String.valueOf(id)});
                return id;
            }
        }
        ContentValues cv = new ContentValues();
        cv.put("url", url);
        cv.put("name", name);
        cv.put("kind", kind);
        return w.insert("nas_libs", null, cv);
    }

    synchronized void deleteNasLib(long id) {
        SQLiteDatabase w = getWritableDatabase();
        w.delete("nas_items", "lib_id=?", new String[]{String.valueOf(id)});
        w.delete("nas_libs", "id=?", new String[]{String.valueOf(id)});
    }

    /** Sustituye el índice de una biblioteca por lo encontrado en el último escaneo. */
    synchronized void replaceNasItems(long libId, List<NasItem> items) {
        SQLiteDatabase w = getWritableDatabase();
        w.beginTransaction();
        try {
            w.delete("nas_items", "lib_id=?", new String[]{String.valueOf(libId)});
            for (NasItem it : items) {
                ContentValues cv = new ContentValues();
                cv.put("url", it.url);
                cv.put("lib_id", libId);
                cv.put("name", it.name);
                cv.put("rel", it.rel);
                cv.put("size", it.size);
                cv.put("date", it.date);
                w.insertWithOnConflict("nas_items", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            }
            ContentValues cv = new ContentValues();
            cv.put("last_scan", System.currentTimeMillis());
            cv.put("count", items.size());
            cv.putNull("error");
            w.update("nas_libs", cv, "id=?", new String[]{String.valueOf(libId)});
            w.setTransactionSuccessful();
        } finally {
            w.endTransaction();
        }
    }

    /** El NAS no respondió: se conserva el índice anterior y se anota el error. */
    synchronized void setNasError(long libId, String error) {
        ContentValues cv = new ContentValues();
        cv.put("error", error);
        cv.put("last_scan", System.currentTimeMillis());
        getWritableDatabase().update("nas_libs", cv, "id=?", new String[]{String.valueOf(libId)});
    }

    synchronized List<NasItem> nasItems() {
        List<NasItem> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT url,lib_id,name,rel,size,date FROM nas_items", null)) {
            while (c.moveToNext()) {
                NasItem it = new NasItem();
                it.url = c.getString(0);
                it.libId = c.getLong(1);
                it.name = c.getString(2);
                it.rel = c.getString(3);
                it.size = c.getLong(4);
                it.date = c.getLong(5);
                out.add(it);
            }
        }
        return out;
    }

    private static void createSmb(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS smb_servers (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT,"
                + " host TEXT, domain TEXT, user TEXT, pass TEXT, guest INTEGER DEFAULT 0)");
    }

    // ------------------------------------------------------------ servidores SMB

    static final class SmbServer {
        long id;
        String name, host, domain, user, pass;
        boolean guest;

        String rootUrl() {
            return "smb://" + host + "/";
        }
    }

    synchronized long saveSmbServer(SmbServer s) {
        ContentValues cv = new ContentValues();
        cv.put("name", s.name);
        cv.put("host", s.host);
        cv.put("domain", s.domain);
        cv.put("user", s.user);
        cv.put("pass", Crypto.encrypt(s.pass));
        cv.put("guest", s.guest ? 1 : 0);
        SQLiteDatabase w = getWritableDatabase();
        if (s.id > 0) {
            w.update("smb_servers", cv, "id=?", new String[]{String.valueOf(s.id)});
            return s.id;
        }
        s.id = w.insert("smb_servers", null, cv);
        return s.id;
    }

    synchronized void deleteSmbServer(long id) {
        getWritableDatabase().delete("smb_servers", "id=?", new String[]{String.valueOf(id)});
    }

    synchronized List<SmbServer> smbServers() {
        List<SmbServer> out = new ArrayList<>();
        List<SmbServer> legacy = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,name,host,domain,user,pass,guest FROM smb_servers ORDER BY name COLLATE NOCASE", null)) {
            while (c.moveToNext()) {
                SmbServer s = new SmbServer();
                s.id = c.getLong(0);
                s.name = c.getString(1);
                s.host = c.getString(2);
                s.domain = c.getString(3);
                s.user = c.getString(4);
                String stored = c.getString(5);
                s.pass = Crypto.decrypt(stored);
                s.guest = c.getInt(6) != 0;
                out.add(s);
                if (stored != null && !stored.isEmpty() && !Crypto.isEncrypted(stored)) legacy.add(s);
            }
        }
        // Contraseñas guardadas por versiones anteriores en texto plano: se cifran ahora
        for (SmbServer s : legacy) {
            try {
                saveSmbServer(s);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    // ------------------------------------------------------------ copia de seguridad

    /** Exporta listas, accesos directos, historial y equipos SMB (sin contraseñas) como JSON. */
    synchronized org.json.JSONObject exportJson() throws org.json.JSONException {
        org.json.JSONObject root = new org.json.JSONObject();
        root.put("format", "videolibrary-backup");
        root.put("version", 1);
        SQLiteDatabase r = getReadableDatabase();
        root.put("progress", dump(r, "SELECT uri,title,position,duration,last_played,watched,extra FROM progress"));
        root.put("playlists", dump(r, "SELECT id,name,created FROM playlists"));
        root.put("playlist_items", dump(r, "SELECT playlist_id,uri,title,pos,extra FROM playlist_items"));
        root.put("shortcuts", dump(r, "SELECT name,kind,location,object_id,created FROM shortcuts"));
        root.put("smb_servers", dump(r, "SELECT name,host,domain,user,guest FROM smb_servers"));
        root.put("nas_libs", dump(r, "SELECT url,name,kind FROM nas_libs"));
        return root;
    }

    private static org.json.JSONArray dump(SQLiteDatabase r, String sql) throws org.json.JSONException {
        org.json.JSONArray arr = new org.json.JSONArray();
        try (Cursor c = r.rawQuery(sql, null)) {
            while (c.moveToNext()) {
                org.json.JSONObject o = new org.json.JSONObject();
                for (int i = 0; i < c.getColumnCount(); i++) {
                    if (c.isNull(i)) continue;
                    if (c.getType(i) == Cursor.FIELD_TYPE_INTEGER) o.put(c.getColumnName(i), c.getLong(i));
                    else o.put(c.getColumnName(i), c.getString(i));
                }
                arr.put(o);
            }
        }
        return arr;
    }

    /** Restaura una copia: añade lo que falte sin borrar lo que ya hay. Devuelve los elementos importados. */
    synchronized int importJson(org.json.JSONObject root) throws org.json.JSONException {
        if (!"videolibrary-backup".equals(root.optString("format"))) throw new org.json.JSONException("formato");
        SQLiteDatabase w = getWritableDatabase();
        int n = 0;
        w.beginTransaction();
        try {
            org.json.JSONArray a = root.optJSONArray("progress");
            for (int i = 0; a != null && i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                ContentValues cv = new ContentValues();
                cv.put("uri", o.getString("uri"));
                cv.put("title", o.optString("title"));
                cv.put("position", o.optLong("position"));
                cv.put("duration", o.optLong("duration"));
                cv.put("last_played", o.optLong("last_played"));
                cv.put("watched", o.optLong("watched"));
                if (o.has("extra")) cv.put("extra", o.optString("extra"));
                if (w.insertWithOnConflict("progress", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1) n++;
            }
            Map<Long, Long> ids = new HashMap<>();
            a = root.optJSONArray("playlists");
            for (int i = 0; a != null && i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                // Una lista con el mismo nombre ya existe: no se duplica (ni sus vídeos)
                try (Cursor c = w.rawQuery("SELECT 1 FROM playlists WHERE name=?", new String[]{o.optString("name")})) {
                    if (c.moveToFirst()) continue;
                }
                ContentValues cv = new ContentValues();
                cv.put("name", o.optString("name"));
                cv.put("created", o.optLong("created"));
                ids.put(o.getLong("id"), w.insert("playlists", null, cv));
                n++;
            }
            a = root.optJSONArray("playlist_items");
            for (int i = 0; a != null && i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                Long id = ids.get(o.getLong("playlist_id"));
                if (id == null) continue;
                ContentValues cv = new ContentValues();
                cv.put("playlist_id", id);
                cv.put("uri", o.getString("uri"));
                cv.put("title", o.optString("title"));
                cv.put("pos", o.optLong("pos"));
                if (o.has("extra")) cv.put("extra", o.optString("extra"));
                w.insert("playlist_items", null, cv);
            }
            a = root.optJSONArray("shortcuts");
            for (int i = 0; a != null && i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String oid = o.has("object_id") ? o.optString("object_id") : null;
                // SQLite no admite enlazar null: sin object_id se compara con IS NULL
                try (Cursor c = oid == null
                        ? w.rawQuery("SELECT 1 FROM shortcuts WHERE kind=? AND location=? AND object_id IS NULL",
                        new String[]{o.optString("kind"), o.optString("location")})
                        : w.rawQuery("SELECT 1 FROM shortcuts WHERE kind=? AND location=? AND object_id=?",
                        new String[]{o.optString("kind"), o.optString("location"), oid})) {
                    if (c.moveToFirst()) continue;
                }
                ContentValues cv = new ContentValues();
                cv.put("name", o.optString("name"));
                cv.put("kind", o.optString("kind"));
                cv.put("location", o.optString("location"));
                if (o.has("object_id")) cv.put("object_id", o.optString("object_id"));
                cv.put("created", o.optLong("created"));
                w.insert("shortcuts", null, cv);
                n++;
            }
            a = root.optJSONArray("smb_servers");
            for (int i = 0; a != null && i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                try (Cursor c = w.rawQuery("SELECT 1 FROM smb_servers WHERE host=? COLLATE NOCASE",
                        new String[]{o.optString("host")})) {
                    if (c.moveToFirst()) continue;
                }
                ContentValues cv = new ContentValues();
                cv.put("name", o.optString("name"));
                cv.put("host", o.optString("host"));
                cv.put("domain", o.optString("domain"));
                cv.put("user", o.optString("user"));
                cv.put("pass", "");
                cv.put("guest", o.optLong("guest"));
                w.insert("smb_servers", null, cv);
                n++;
            }
            a = root.optJSONArray("nas_libs");
            for (int i = 0; a != null && i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                ContentValues cv = new ContentValues();
                cv.put("url", o.getString("url"));
                cv.put("name", o.optString("name"));
                cv.put("kind", o.optLong("kind"));
                if (w.insertWithOnConflict("nas_libs", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1) n++;
            }
            w.setTransactionSuccessful();
        } finally {
            w.endTransaction();
        }
        return n;
    }

    /** Servidor guardado para un equipo (por nombre o IP), o null. */
    synchronized SmbServer smbServerFor(String host) {
        for (SmbServer s : smbServers()) if (s.host.equalsIgnoreCase(host)) return s;
        return null;
    }

    // ------------------------------------------------------------ progreso

    static final class Progress {
        String uri, title, extra;
        long position, duration, lastPlayed;
        boolean watched;

        float fraction() {
            if (watched) return 1f;
            return duration > 0 ? Math.min(1f, (float) position / duration) : 0f;
        }
    }

    synchronized void saveProgress(String uri, String title, long pos, long dur, boolean watched, String extra) {
        ContentValues cv = new ContentValues();
        cv.put("uri", uri);
        cv.put("title", title);
        cv.put("position", watched ? 0 : pos);
        cv.put("duration", dur);
        cv.put("last_played", System.currentTimeMillis());
        cv.put("watched", watched ? 1 : 0);
        cv.put("extra", extra);
        getWritableDatabase().insertWithOnConflict("progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized Progress progress(String uri) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT uri,title,position,duration,last_played,watched,extra FROM progress WHERE uri=?",
                new String[]{uri})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    synchronized Map<String, Progress> allProgress() {
        Map<String, Progress> map = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT uri,title,position,duration,last_played,watched,extra FROM progress", null)) {
            while (c.moveToNext()) {
                Progress p = read(c);
                map.put(p.uri, p);
            }
        }
        return map;
    }

    synchronized List<Progress> recentlyWatched(int limit) {
        List<Progress> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT uri,title,position,duration,last_played,watched,extra FROM progress"
                        + " ORDER BY last_played DESC LIMIT " + limit, null)) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    synchronized void removeProgress(String uri) {
        getWritableDatabase().delete("progress", "uri=?", new String[]{uri});
    }

    synchronized void clearHistory() {
        getWritableDatabase().delete("progress", null, null);
    }

    private static Progress read(Cursor c) {
        Progress p = new Progress();
        p.uri = c.getString(0);
        p.title = c.getString(1);
        p.position = c.getLong(2);
        p.duration = c.getLong(3);
        p.lastPlayed = c.getLong(4);
        p.watched = c.getInt(5) != 0;
        p.extra = c.getString(6);
        return p;
    }

    // ------------------------------------------------------------ listas

    static final class Playlist {
        long id;
        String name;
        int count;
        String firstUri;
    }

    static final class PlaylistItem {
        String uri, title, extra;
        int pos;
    }

    synchronized long createPlaylist(String name) {
        ContentValues cv = new ContentValues();
        cv.put("name", name);
        cv.put("created", System.currentTimeMillis());
        return getWritableDatabase().insert("playlists", null, cv);
    }

    synchronized void renamePlaylist(long id, String name) {
        ContentValues cv = new ContentValues();
        cv.put("name", name);
        getWritableDatabase().update("playlists", cv, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void deletePlaylist(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("playlist_items", "playlist_id=?", new String[]{String.valueOf(id)});
        db.delete("playlists", "id=?", new String[]{String.valueOf(id)});
    }

    synchronized List<Playlist> playlists() {
        List<Playlist> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT p.id, p.name, (SELECT COUNT(*) FROM playlist_items i WHERE i.playlist_id=p.id),"
                        + " (SELECT uri FROM playlist_items i WHERE i.playlist_id=p.id ORDER BY pos LIMIT 1)"
                        + " FROM playlists p ORDER BY p.name COLLATE NOCASE", null)) {
            while (c.moveToNext()) {
                Playlist p = new Playlist();
                p.id = c.getLong(0);
                p.name = c.getString(1);
                p.count = c.getInt(2);
                p.firstUri = c.getString(3);
                out.add(p);
            }
        }
        return out;
    }

    synchronized List<PlaylistItem> playlistItems(long id) {
        List<PlaylistItem> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT uri,title,pos,extra FROM playlist_items WHERE playlist_id=? ORDER BY pos",
                new String[]{String.valueOf(id)})) {
            while (c.moveToNext()) {
                PlaylistItem it = new PlaylistItem();
                it.uri = c.getString(0);
                it.title = c.getString(1);
                it.pos = c.getInt(2);
                it.extra = c.getString(3);
                out.add(it);
            }
        }
        return out;
    }

    synchronized int addToPlaylist(long id, List<String[]> items) {
        SQLiteDatabase db = getWritableDatabase();
        int next = 0;
        try (Cursor c = db.rawQuery("SELECT COALESCE(MAX(pos),-1)+1 FROM playlist_items WHERE playlist_id=?",
                new String[]{String.valueOf(id)})) {
            if (c.moveToFirst()) next = c.getInt(0);
        }
        int added = 0;
        for (String[] it : items) {
            try (Cursor c = db.rawQuery("SELECT 1 FROM playlist_items WHERE playlist_id=? AND uri=?",
                    new String[]{String.valueOf(id), it[0]})) {
                if (c.moveToFirst()) continue;
            }
            ContentValues cv = new ContentValues();
            cv.put("playlist_id", id);
            cv.put("uri", it[0]);
            cv.put("title", it[1]);
            cv.put("extra", it.length > 2 ? it[2] : null);
            cv.put("pos", next++);
            db.insert("playlist_items", null, cv);
            added++;
        }
        return added;
    }

    synchronized void removeFromPlaylist(long id, List<String> uris) {
        for (String u : uris) {
            getWritableDatabase().delete("playlist_items", "playlist_id=? AND uri=?",
                    new String[]{String.valueOf(id), u});
        }
    }

    // ------------------------------------------------------------ accesos directos

    static final class Shortcut {
        long id;
        String name, kind, location, objectId;
    }

    synchronized void addShortcut(String name, String kind, String location, String objectId) {
        ContentValues cv = new ContentValues();
        cv.put("name", name);
        cv.put("kind", kind);
        cv.put("location", location);
        cv.put("object_id", objectId);
        cv.put("created", System.currentTimeMillis());
        getWritableDatabase().insert("shortcuts", null, cv);
    }

    synchronized void deleteShortcut(long id) {
        getWritableDatabase().delete("shortcuts", "id=?", new String[]{String.valueOf(id)});
    }

    synchronized void renameShortcut(long id, String name) {
        ContentValues cv = new ContentValues();
        cv.put("name", name);
        getWritableDatabase().update("shortcuts", cv, "id=?", new String[]{String.valueOf(id)});
    }

    synchronized List<Shortcut> shortcuts() {
        List<Shortcut> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,name,kind,location,object_id FROM shortcuts ORDER BY name COLLATE NOCASE", null)) {
            while (c.moveToNext()) {
                Shortcut s = new Shortcut();
                s.id = c.getLong(0);
                s.name = c.getString(1);
                s.kind = c.getString(2);
                s.location = c.getString(3);
                s.objectId = c.getString(4);
                out.add(s);
            }
        }
        return out;
    }
}
