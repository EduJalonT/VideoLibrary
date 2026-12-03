package com.videolibrary.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import jcifs.SmbRandomAccess;
import jcifs.smb.SmbFile;

/**
 * Servidor HTTP de la app, con soporte de rangos para poder avanzar y retroceder.
 * <ul>
 * <li>En 127.0.0.1 (siempre): entrega vídeos SMB al reproductor y a las miniaturas.</li>
 * <li>En la Wi-Fi (solo mientras se envía a un Chromecast): entrega el vídeo que se está enviando
 * (SMB, del teléfono o de una carpeta). Cada dirección lleva una clave aleatoria, así que nadie
 * más de la red puede pedir archivos.</li>
 * </ul>
 */
final class SmbProxy {

    private static SmbProxy instance;

    static synchronized SmbProxy get(Context c) {
        if (instance == null) instance = new SmbProxy(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private ServerSocket local, lan;
    private final String token;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    private SmbProxy(Context c) {
        ctx = c;
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x));
        token = sb.toString();
    }

    /** URL http local para una ruta smb://… (solo accesible desde el propio teléfono). */
    synchronized String url(String uri) {
        if (local == null || local.isClosed()) local = listen("127.0.0.1");
        return build("127.0.0.1", local.getLocalPort(), uri);
    }

    /** URL accesible desde la Wi-Fi (para el Chromecast). Abre el servidor de red si hace falta. */
    synchronized String lanUrl(String uri) {
        InetAddress ip = Smb.wifiAddress();
        if (!(ip instanceof Inet4Address)) return null;
        if (lan == null || lan.isClosed()) lan = listen("0.0.0.0");
        return build(ip.getHostAddress(), lan.getLocalPort(), uri);
    }

    /** Cierra el acceso desde la red (al dejar de enviar al Chromecast). */
    synchronized void stopLan() {
        if (lan != null) {
            try {
                lan.close();
            } catch (Exception ignored) {
            }
            lan = null;
        }
    }

    private String build(String host, int port, String uri) {
        String name = uri.substring(uri.lastIndexOf('/') + 1);
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        if (name.isEmpty()) name = "video";
        try {
            return "http://" + host + ":" + port + "/" + token + "/v/" + Uri.encode(name) + "?u="
                    + URLEncoder.encode(uri, "UTF-8");
        } catch (Exception e) {
            return uri;
        }
    }

    private ServerSocket listen(String bind) {
        try {
            final ServerSocket s = new ServerSocket(0, 16, InetAddress.getByName(bind));
            Thread t = new Thread(() -> {
                while (!s.isClosed()) {
                    try {
                        final Socket c = s.accept();
                        pool.execute(() -> handle(c));
                    } catch (Exception ignored) {
                    }
                }
            }, "media-server");
            t.setDaemon(true);
            t.start();
            return s;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Fuente de bytes con acceso aleatorio (SMB, archivo o contenido del teléfono). */
    private interface Source extends AutoCloseable {
        long length() throws Exception;

        void seek(long pos) throws Exception;

        int read(byte[] b, int off, int len) throws Exception;
    }

    private Source open(String uri) throws Exception {
        if (uri.startsWith("smb://")) {
            final SmbFile f = new SmbFile(uri, Smb.contextFor(ctx, uri));
            final long len = f.length();
            final SmbRandomAccess raf = f.openRandomAccess("r");
            return new Source() {
                public long length() { return len; }
                public void seek(long p) throws Exception { raf.seek(p); }
                public int read(byte[] b, int o, int l) throws Exception { return raf.read(b, o, l); }
                public void close() throws Exception { raf.close(); }
            };
        }
        if (uri.startsWith("file:") || uri.startsWith("/")) {
            final RandomAccessFile raf = new RandomAccessFile(uri.startsWith("/") ? uri : Uri.parse(uri).getPath(), "r");
            return new Source() {
                public long length() throws Exception { return raf.length(); }
                public void seek(long p) throws Exception { raf.seek(p); }
                public int read(byte[] b, int o, int l) throws Exception { return raf.read(b, o, l); }
                public void close() throws Exception { raf.close(); }
            };
        }
        if (uri.startsWith("content:")) {
            final AssetFileDescriptor afd = ctx.getContentResolver().openAssetFileDescriptor(Uri.parse(uri), "r");
            if (afd == null) throw new java.io.FileNotFoundException(uri);
            final FileInputStream fis = afd.createInputStream();
            final FileChannel ch = fis.getChannel();
            final long base = afd.getStartOffset();
            final long len = afd.getLength() >= 0 ? afd.getLength() : ch.size() - base;
            return new Source() {
                public long length() { return len; }
                public void seek(long p) throws Exception { ch.position(base + p); }
                public int read(byte[] b, int o, int l) throws Exception { return ch.read(ByteBuffer.wrap(b, o, l)); }
                public void close() throws Exception { fis.close(); afd.close(); }
            };
        }
        throw new java.io.FileNotFoundException(uri);
    }

    private void handle(Socket sock) {
        try (Socket c = sock) {
            c.setSoTimeout(60000);
            BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1));
            String request = in.readLine();
            if (request == null) return;
            String[] parts = request.split(" ");
            if (parts.length < 2) return;
            boolean head = "HEAD".equals(parts[0]);
            long rangeStart = 0, rangeEnd = -1;
            boolean ranged = false;
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Range")) {
                    String v = line.substring(colon + 1).trim();
                    if (v.startsWith("bytes=")) {
                        String[] r = v.substring(6).split(",")[0].split("-", -1);
                        try {
                            if (!r[0].isEmpty()) rangeStart = Long.parseLong(r[0].trim());
                            if (r.length > 1 && !r[1].isEmpty()) rangeEnd = Long.parseLong(r[1].trim());
                            ranged = true;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            String path = parts[1];
            int q = path.indexOf("?u=");
            OutputStream out = c.getOutputStream();
            if (q < 0 || !path.startsWith("/" + token + "/")) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            String uri = URLDecoder.decode(path.substring(q + 3), "UTF-8");
            try (Source src = open(uri)) {
                long len = src.length();
                if (rangeEnd < 0 || rangeEnd >= len) rangeEnd = len - 1;
                if (rangeStart >= len && len > 0) {
                    out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + len
                            + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    return;
                }
                long count = Math.max(0, rangeEnd - rangeStart + 1);
                StringBuilder h = new StringBuilder();
                h.append(ranged ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
                h.append("Content-Type: ").append(mime(path.substring(0, q))).append("\r\n");
                h.append("Accept-Ranges: bytes\r\n");
                h.append("Access-Control-Allow-Origin: *\r\n");
                h.append("Content-Length: ").append(count).append("\r\n");
                if (ranged) h.append("Content-Range: bytes ").append(rangeStart).append('-').append(rangeEnd)
                        .append('/').append(len).append("\r\n");
                h.append("Connection: close\r\n\r\n");
                out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
                if (head || count == 0) {
                    out.flush();
                    return;
                }
                src.seek(rangeStart);
                byte[] buf = new byte[256 * 1024];
                long left = count;
                while (left > 0) {
                    int n = src.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
                out.flush();
            }
        } catch (Exception ignored) {
            // el reproductor cierra la conexión al saltar a otra posición: es normal
        }
    }

    static String mime(String name) {
        String n = Uri.decode(name).toLowerCase(Locale.ROOT);
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".ts") || n.endsWith(".m2ts") || n.endsWith(".mts")) return "video/mp2t";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".wmv")) return "video/x-ms-wmv";
        if (n.endsWith(".flv")) return "video/x-flv";
        if (n.endsWith(".mpg") || n.endsWith(".mpeg") || n.endsWith(".vob")) return "video/mpeg";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".srt")) return "application/x-subrip";
        if (n.endsWith(".vtt")) return "text/vtt";
        return "video/mp4";
    }
}
