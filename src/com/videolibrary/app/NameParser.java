package com.videolibrary.app;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Clasifica vídeos en películas, episodios de series o sin indexar a partir del nombre (sin internet). */
final class NameParser {

    static final int UNINDEXED = 0, MOVIE = 1, EPISODE = 2;

    static final class Info {
        int kind = UNINDEXED;
        String title = "";   // película o nombre de la serie
        int year;
        int season;
        int episode;
    }

    private static final Pattern SXE = Pattern.compile(
            "(?i)^(.*?)[\\s._\\-\\[\\(]*\\bs(\\d{1,2})[\\s._\\-]*e(\\d{1,3})");
    private static final Pattern NXN = Pattern.compile(
            "(?i)^(.*?)[\\s._\\-\\[\\(]+(\\d{1,2})x(\\d{2,3})(?!\\d)");
    private static final Pattern TEMP = Pattern.compile(
            "(?i)^(.*?)(?:temporada|season)[\\s._\\-]*(\\d{1,2}).*?(?:cap[ií]tulo|episodio|episode|ep|cap)[\\s._\\-]*(\\d{1,3})");
    private static final Pattern YEAR = Pattern.compile(
            "^(.*?)[\\s._\\-\\(\\[]+((?:19|20)\\d{2})(?=[\\s._\\-\\)\\]]|$)");
    private static final Pattern JUNK = Pattern.compile(
            "(?i)[\\s._\\-\\[\\(]+(2160p|1080p|720p|480p|4k|uhd|hdr|x264|x265|h264|h265|hevc|bluray|brrip|bdrip|"
                    + "web-?dl|webrip|hdrip|dvdrip|hdtv|aac|ac3|dts|latino|castellano|spanish|dual|subs?|extended|"
                    + "remastered|proper|repack|10bit)\\b.*$");

    private static final String[] NOT_MOVIE_DIRS = {"DCIM/", "WhatsApp", "Telegram", "Screenrecorder", "Screen",
            "Snapchat", "Instagram", "TikTok", "Download/Messenger", "Recordings"};

    static Info parse(String fileName, long durationMs, String relPath) {
        Info info = new Info();
        String base = fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);

        Matcher m = SXE.matcher(base);
        if (!m.find()) {
            m = NXN.matcher(base);
            if (!m.find()) {
                m = TEMP.matcher(base);
                if (!m.find()) m = null;
            }
        }
        if (m != null) {
            String show = clean(m.group(1));
            if (show.isEmpty()) show = folderName(relPath);
            if (!show.isEmpty()) {
                info.kind = EPISODE;
                info.title = show;
                info.season = parseInt(m.group(2));
                info.episode = parseInt(m.group(3));
                return info;
            }
        }

        boolean camera = false;
        if (relPath != null) {
            for (String d : NOT_MOVIE_DIRS) {
                if (relPath.contains(d)) {
                    camera = true;
                    break;
                }
            }
        }
        Matcher y = YEAR.matcher(base);
        if (y.find() && !clean(y.group(1)).isEmpty()) {
            info.kind = MOVIE;
            info.title = clean(y.group(1));
            info.year = parseInt(y.group(2));
            return info;
        }
        if (!camera && durationMs >= 45L * 60 * 1000) {
            info.kind = MOVIE;
            info.title = clean(base);
            return info;
        }
        info.title = base;
        return info;
    }

    private static final Pattern SEASON_DIR = Pattern.compile("(?i)^(?:temporada|season|series|s)\\s*(\\d{1,2})$");
    private static final Pattern NUMBER = Pattern.compile("(?<![\\dx])(\\d{1,3})(?![\\dp])");

    /**
     * Clasifica un vídeo de una biblioteca del NAS según su nombre y las carpetas que lo contienen (rel, relativa
     * a la biblioteca). En películas entiende «Película (2010).mkv» y «Película (2010)/archivo.mkv»; en series
     * manda la carpeta de la serie, como en Plex. libKind es MOVIE o EPISODE.
     */
    static Info parseNas(String name, String rel, int libKind) {
        String[] segs = rel == null || rel.isEmpty() ? new String[0] : rel.split("/");
        String parent = segs.length > 0 ? segs[segs.length - 1] : "";
        Info f = parse(name, 0, rel);

        if (libKind == EPISODE) {
            String show = segs.length > 0 && !SEASON_DIR.matcher(segs[0].trim()).matches() ? folderTitle(segs[0]) : "";
            if (f.kind == EPISODE) {
                if (!show.isEmpty()) f.title = show;
                return f;
            }
            Info e = new Info();
            e.kind = EPISODE;
            e.title = !show.isEmpty() ? show : clean(stripExt(name));
            e.season = 1;
            for (String s : segs) {
                Matcher sm = SEASON_DIR.matcher(s.trim());
                if (sm.matches()) e.season = parseInt(sm.group(1));
            }
            Matcher nm = NUMBER.matcher(stripExt(name));
            if (nm.find()) e.episode = parseInt(nm.group(1));
            return e;
        }

        if (f.kind == EPISODE) return f; // una serie metida entre las películas
        if (!parent.isEmpty() && (f.kind != MOVIE || f.year == 0)) {
            Info d = parse(parent + ".dir", 0, null);
            if (d.kind == MOVIE && d.year > 0) return d;
        }
        if (f.kind == MOVIE) return f;
        Info m = new Info();
        m.kind = MOVIE;
        m.title = clean(stripExt(name));
        if (m.title.isEmpty()) m.title = stripExt(name);
        return m;
    }

    private static String folderTitle(String folder) {
        Info d = parse(folder + ".dir", 0, null);
        String t = d.kind == MOVIE ? d.title : clean(folder);
        return t.isEmpty() ? folder : t;
    }

    private static String stripExt(String n) {
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** Limpia un nombre: separadores, etiquetas de calidad, corchetes… */
    static String clean(String s) {
        if (s == null) return "";
        String t = JUNK.matcher(s).replaceFirst("");
        t = t.replaceAll("\\[[^\\]]*\\]", " ").replaceAll("\\{[^}]*\\}", " ");
        t = t.replace('.', ' ').replace('_', ' ');
        t = t.replaceAll("\\s+", " ").trim();
        t = t.replaceAll("[\\s\\-–:(]+$", "").replaceAll("^[\\s\\-–:)]+", "").trim();
        if (!t.isEmpty() && t.equals(t.toLowerCase(Locale.ROOT))) t = titleCase(t);
        return t;
    }

    private static String titleCase(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean up = true;
        for (char c : s.toCharArray()) {
            sb.append(up ? Character.toUpperCase(c) : c);
            up = c == ' ' || c == '-';
        }
        return sb.toString();
    }

    private static String folderName(String relPath) {
        if (relPath == null) return "";
        String p = relPath.endsWith("/") ? relPath.substring(0, relPath.length() - 1) : relPath;
        int i = p.lastIndexOf('/');
        String last = i >= 0 ? p.substring(i + 1) : p;
        if (last.toLowerCase(Locale.ROOT).matches("(temporada|season|s)\\s*\\d+")) {
            String parent = i > 0 ? p.substring(0, i) : "";
            int j = parent.lastIndexOf('/');
            last = j >= 0 ? parent.substring(j + 1) : parent;
        }
        return clean(last);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }
}
