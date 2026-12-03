package com.videolibrary.app;

import android.net.Uri;

import java.io.File;

/** Elemento genérico que se muestra en la lista (vídeo, carpeta, serie, lista, servidor…). */
final class Entry {
    static final int VIDEO = 0;      // vídeo de MediaStore
    static final int FOLDER = 1;     // carpeta (bucket) de MediaStore
    static final int SHOW = 2;       // serie
    static final int SEASON = 3;     // temporada
    static final int PLAYLIST = 4;   // lista de reproducción
    static final int DIR = 5;        // carpeta del explorador de archivos
    static final int FILE = 6;       // archivo de vídeo del explorador
    static final int SERVER = 7;     // servidor UPnP/DLNA
    static final int CONTAINER = 8;  // carpeta dentro de un servidor UPnP
    static final int NET_VIDEO = 9;  // vídeo en red (http)
    static final int SHORTCUT = 10;  // acceso directo de red
    static final int ACTION = 11;    // acción (p. ej. "Nueva lista")
    static final int STORAGE = 12;   // raíz de almacenamiento
    static final int SMB_SERVER = 13; // equipo con carpetas compartidas (guardado o encontrado)
    static final int SMB_DIR = 14;    // recurso compartido o carpeta SMB
    static final int SMB_FILE = 15;   // vídeo en carpeta SMB

    final int type;
    String title;
    String subtitle = "";
    String key;          // uri, ruta, id…
    VideoItem video;
    long thumbId = -1;
    String thumbPath;
    String thumbUrl;
    String posterUrl;   // póster de TMDb (tiene prioridad sobre la miniatura)
    int icon;
    long durationMs = -1;
    long date;
    long size;
    int count;
    String extra;
    String extra2;
    Object obj;
    boolean dim;        // vídeo del NAS sin conexión: se muestra atenuado

    Entry(int type, String title, String key) {
        this.type = type;
        this.title = title != null ? title : "";
        this.key = key;
    }

    static Entry of(VideoItem v) {
        Entry e = new Entry(VIDEO, v.name, v.uriString);
        e.video = v;
        e.thumbId = v.id;
        e.durationMs = v.durationMs;
        e.date = v.dateMs;
        e.size = v.size;
        return e;
    }

    boolean isPlayable() {
        return type == VIDEO || type == FILE || type == NET_VIDEO || type == SMB_FILE;
    }

    String playUri() {
        if (type == VIDEO) return video.uriString;
        if (type == FILE) return Uri.fromFile(new File(key)).toString();
        return key;
    }

    /** Ruta en disco si se conoce (para buscar subtítulos .srt). */
    String localPath() {
        if (type == VIDEO) return video.guessPath();
        if (type == FILE) return key;
        return null;
    }
}
