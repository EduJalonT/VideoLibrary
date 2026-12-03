package com.videolibrary.app;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Cliente mínimo del protocolo Cast (v2) para enviar vídeos a un Chromecast o a una TV con Google TV,
 * usando el reproductor multimedia predeterminado del propio dispositivo (no hace falta el SDK de Google).
 */
final class CastClient {

    /** Dispositivo encontrado en la red. */
    static final class Device {
        String name, host, model;
        int port;

        @Override
        public String toString() {
            return name;
        }
    }

    interface DiscoveryListener {
        void onDevices(List<Device> devices);
    }

    interface Listener {
        /** state: IDLE, BUFFERING, PLAYING, PAUSED; positionMs y durationMs pueden ser -1. */
        void onStatus(String state, long positionMs, long durationMs, String idleReason);

        void onDisconnected(String reason);
    }

    private static final String DEFAULT_APP = "CC1AD845";
    private static final String NS_CONN = "urn:x-cast:com.google.cast.tp.connection";
    private static final String NS_HEART = "urn:x-cast:com.google.cast.tp.heartbeat";
    private static final String NS_RECV = "urn:x-cast:com.google.cast.receiver";
    private static final String NS_MEDIA = "urn:x-cast:com.google.cast.media";
    private static final String SENDER = "sender-videos";

    // ------------------------------------------------------------------ descubrimiento (mDNS)

    private static NsdManager.DiscoveryListener discovery;

    /** Busca dispositivos durante unos segundos; llama al listener (en el hilo principal) al encontrar cada uno. */
    static void discover(Context ctx, final DiscoveryListener l, long timeoutMs) {
        final NsdManager nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        final Handler main = new Handler(Looper.getMainLooper());
        final Map<String, Device> found = new LinkedHashMap<>();
        final List<NsdServiceInfo> queue = new ArrayList<>();
        final boolean[] resolving = {false};
        stopDiscovery(ctx);
        final Runnable[] next = new Runnable[1];
        next[0] = () -> {
            synchronized (queue) {
                if (resolving[0] || queue.isEmpty()) return;
                resolving[0] = true;
                NsdServiceInfo info = queue.remove(0);
                nsd.resolveService(info, new NsdManager.ResolveListener() {
                    @Override
                    public void onResolveFailed(NsdServiceInfo si, int err) {
                        synchronized (queue) {
                            resolving[0] = false;
                        }
                        main.post(next[0]);
                    }

                    @Override
                    public void onServiceResolved(NsdServiceInfo si) {
                        Device d = new Device();
                        d.host = si.getHost() != null ? si.getHost().getHostAddress() : null;
                        d.port = si.getPort();
                        Map<String, byte[]> attrs = si.getAttributes();
                        d.name = attr(attrs, "fn", si.getServiceName());
                        d.model = attr(attrs, "md", "");
                        synchronized (queue) {
                            resolving[0] = false;
                        }
                        main.post(() -> {
                            if (d.host != null) {
                                found.put(d.host, d);
                                l.onDevices(new ArrayList<>(found.values()));
                            }
                            next[0].run();
                        });
                    }
                });
            }
        };
        discovery = new NsdManager.DiscoveryListener() {
            public void onStartDiscoveryFailed(String t, int e) {
            }

            public void onStopDiscoveryFailed(String t, int e) {
            }

            public void onDiscoveryStarted(String t) {
            }

            public void onDiscoveryStopped(String t) {
            }

            public void onServiceFound(NsdServiceInfo si) {
                synchronized (queue) {
                    queue.add(si);
                }
                main.post(next[0]);
            }

            public void onServiceLost(NsdServiceInfo si) {
            }
        };
        try {
            nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception ignored) {
        }
        main.postDelayed(() -> stopDiscovery(ctx), timeoutMs);
    }

    static void stopDiscovery(Context ctx) {
        if (discovery == null) return;
        try {
            ((NsdManager) ctx.getSystemService(Context.NSD_SERVICE)).stopServiceDiscovery(discovery);
        } catch (Exception ignored) {
        }
        discovery = null;
    }

    private static String attr(Map<String, byte[]> a, String k, String def) {
        byte[] v = a != null ? a.get(k) : null;
        return v != null && v.length > 0 ? new String(v, StandardCharsets.UTF_8) : def;
    }

    // ------------------------------------------------------------------ sesión

    final Device device;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private SSLSocket socket;
    private OutputStream out;
    private volatile boolean closed;
    private int requestId = 1;
    private String transportId, sessionId;
    private long mediaSessionId = -1;
    private JSONObject pendingLoad;
    volatile String state = "IDLE";
    volatile long positionMs, durationMs = -1;
    private volatile long positionAt;
    private volatile double rate = 1;

    CastClient(Device d, Listener l) {
        device = d;
        listener = l;
    }

    /** Conecta, abre el reproductor del Chromecast y carga el vídeo. Todo en segundo plano. */
    void load(String url, String mime, String title, long startMs) {
        try {
            JSONObject media = new JSONObject();
            media.put("contentId", url);
            media.put("contentType", mime);
            media.put("streamType", "BUFFERED");
            JSONObject meta = new JSONObject();
            meta.put("metadataType", 0);
            meta.put("title", title);
            media.put("metadata", meta);
            JSONObject msg = new JSONObject();
            msg.put("type", "LOAD");
            msg.put("media", media);
            msg.put("autoplay", true);
            msg.put("currentTime", startMs / 1000.0);
            pendingLoad = msg;
        } catch (Exception ignored) {
        }
        if (socket == null) {
            Thread t = new Thread(this::run, "cast");
            t.setDaemon(true);
            t.start();
        } else if (transportId != null) {
            sendLoad();
        }
    }

    private void run() {
        try {
            SSLContext sc = SSLContext.getInstance("TLS");
            // Los Chromecast usan certificados propios (no de una autoridad pública); solo se usa en tu red local
            sc.init(null, new TrustManager[]{new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) {
                }

                public void checkServerTrusted(X509Certificate[] c, String a) {
                }

                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }}, null);
            socket = (SSLSocket) sc.getSocketFactory().createSocket();
            socket.connect(new InetSocketAddress(device.host, device.port > 0 ? device.port : 8009), 5000);
            socket.setSoTimeout(15000);
            socket.startHandshake();
            out = socket.getOutputStream();
            send(NS_CONN, "receiver-0", "{\"type\":\"CONNECT\"}");
            send(NS_RECV, "receiver-0", "{\"type\":\"LAUNCH\",\"appId\":\"" + DEFAULT_APP + "\",\"requestId\":" + (requestId++) + "}");
            main.postDelayed(heartbeat, 5000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            while (!closed) {
                int len = in.readInt();
                if (len <= 0 || len > 1 << 20) throw new java.io.IOException("trama inválida");
                byte[] buf = new byte[len];
                in.readFully(buf);
                onMessage(buf);
            }
        } catch (Exception e) {
            if (!closed) fail("Se perdió la conexión con " + device.name);
        }
    }

    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            if (closed) return;
            send(NS_HEART, "receiver-0", "{\"type\":\"PING\"}");
            main.postDelayed(this, 5000);
        }
    };

    private void onMessage(byte[] frame) throws Exception {
        String ns = null, payload = null, src = null;
        int p = 0;
        while (p < frame.length) {
            long key = 0;
            int shift = 0;
            int b;
            do {
                b = frame[p++] & 0xFF;
                key |= (long) (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            int field = (int) (key >>> 3), wire = (int) (key & 7);
            if (wire == 0) {
                do {
                    b = frame[p++] & 0xFF;
                } while ((b & 0x80) != 0);
            } else if (wire == 2) {
                long l = 0;
                shift = 0;
                do {
                    b = frame[p++] & 0xFF;
                    l |= (long) (b & 0x7F) << shift;
                    shift += 7;
                } while ((b & 0x80) != 0);
                String s = new String(frame, p, (int) l, StandardCharsets.UTF_8);
                p += (int) l;
                if (field == 2) src = s;
                else if (field == 4) ns = s;
                else if (field == 6) payload = s;
            } else {
                return;
            }
        }
        if (payload == null || ns == null) return;
        JSONObject j = new JSONObject(payload);
        String type = j.optString("type");
        if (NS_HEART.equals(ns) && "PING".equals(type)) {
            send(NS_HEART, src != null ? src : "receiver-0", "{\"type\":\"PONG\"}");
        } else if (NS_CONN.equals(ns) && "CLOSE".equals(type)) {
            fail(device.name + " cerró la sesión");
        } else if (NS_RECV.equals(ns) && "RECEIVER_STATUS".equals(type)) {
            JSONArray apps = j.optJSONObject("status") != null ? j.getJSONObject("status").optJSONArray("applications") : null;
            String newTransport = null;
            for (int i = 0; apps != null && i < apps.length(); i++) {
                JSONObject a = apps.getJSONObject(i);
                if (DEFAULT_APP.equals(a.optString("appId"))) {
                    newTransport = a.optString("transportId");
                    sessionId = a.optString("sessionId");
                }
            }
            if (newTransport == null && transportId != null) {
                fail("El reproductor de " + device.name + " se cerró");
            } else if (newTransport != null && !newTransport.equals(transportId)) {
                transportId = newTransport;
                send(NS_CONN, transportId, "{\"type\":\"CONNECT\"}");
                sendLoad();
            }
        } else if (NS_MEDIA.equals(ns) && "MEDIA_STATUS".equals(type)) {
            JSONArray st = j.optJSONArray("status");
            if (st == null || st.length() == 0) return;
            JSONObject s = st.getJSONObject(0);
            mediaSessionId = s.optLong("mediaSessionId", mediaSessionId);
            state = s.optString("playerState", state);
            rate = s.optDouble("playbackRate", 1);
            if (s.has("currentTime")) {
                positionMs = (long) (s.optDouble("currentTime") * 1000);
                positionAt = System.currentTimeMillis();
            }
            JSONObject m = s.optJSONObject("media");
            if (m != null && m.has("duration")) durationMs = (long) (m.optDouble("duration") * 1000);
            final String idle = s.optString("idleReason", null);
            final String fs = state;
            final long pos = positionMs, dur = durationMs;
            main.post(() -> listener.onStatus(fs, pos, dur, idle));
        } else if (NS_MEDIA.equals(ns) && ("LOAD_FAILED".equals(type) || "LOAD_CANCELLED".equals(type)
                || "INVALID_REQUEST".equals(type))) {
            main.post(() -> listener.onStatus("IDLE", -1, -1, "ERROR"));
        }
    }

    private void sendLoad() {
        JSONObject l = pendingLoad;
        if (l == null || transportId == null) return;
        pendingLoad = null;
        try {
            l.put("requestId", requestId++);
            l.put("sessionId", sessionId);
            send(NS_MEDIA, transportId, l.toString());
        } catch (Exception ignored) {
        }
    }

    /** Posición estimada ahora mismo (el Chromecast solo informa al cambiar de estado). */
    long currentPosition() {
        if ("PLAYING".equals(state) && positionAt > 0)
            return positionMs + (long) ((System.currentTimeMillis() - positionAt) * rate);
        return positionMs;
    }

    boolean isPlaying() {
        return "PLAYING".equals(state) || "BUFFERING".equals(state);
    }

    void play() {
        media("PLAY", null);
    }

    void pause() {
        media("PAUSE", null);
    }

    void seek(long ms) {
        positionMs = ms;
        positionAt = System.currentTimeMillis();
        media("SEEK", ms);
    }

    void setVolume(float level) {
        send(NS_RECV, "receiver-0", "{\"type\":\"SET_VOLUME\",\"volume\":{\"level\":" + level + "},\"requestId\":"
                + (requestId++) + "}");
    }

    private void media(String type, Long seekMs) {
        if (transportId == null || mediaSessionId < 0) return;
        try {
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("mediaSessionId", mediaSessionId);
            o.put("requestId", requestId++);
            if (seekMs != null) o.put("currentTime", seekMs / 1000.0);
            send(NS_MEDIA, transportId, o.toString());
        } catch (Exception ignored) {
        }
    }

    /** Detiene la reproducción en la TV y cierra la sesión. */
    void stop() {
        if (closed) return;
        if (sessionId != null) {
            send(NS_RECV, "receiver-0", "{\"type\":\"STOP\",\"sessionId\":\"" + sessionId + "\",\"requestId\":"
                    + (requestId++) + "}");
        }
        close();
    }

    void close() {
        closed = true;
        main.removeCallbacks(heartbeat);
        writer.execute(() -> {
            try {
                if (socket != null) socket.close();
            } catch (Exception ignored) {
            }
        });
        writer.shutdown();
    }

    private void fail(String reason) {
        if (closed) return;
        close();
        main.post(() -> listener.onDisconnected(reason));
    }

    // ------------------------------------------------------------------ envío (protobuf CastMessage)

    private void send(final String ns, final String dest, final String json) {
        if (closed && !json.contains("\"STOP\"")) return;
        try {
            writer.execute(() -> {
                try {
                    ByteArrayOutputStream m = new ByteArrayOutputStream();
                    varintField(m, 1, 0);            // protocol_version CASTV2_1_0
                    stringField(m, 2, SENDER);       // source_id
                    stringField(m, 3, dest);         // destination_id
                    stringField(m, 4, ns);           // namespace
                    varintField(m, 5, 0);            // payload_type STRING
                    stringField(m, 6, json);         // payload_utf8
                    byte[] body = m.toByteArray();
                    synchronized (this) {
                        if (out == null) return;
                        out.write(new byte[]{(byte) (body.length >>> 24), (byte) (body.length >>> 16),
                                (byte) (body.length >>> 8), (byte) body.length});
                        out.write(body);
                        out.flush();
                    }
                } catch (Exception e) {
                    if (!closed) fail("Se perdió la conexión con " + device.name);
                }
            });
        } catch (Exception ignored) {
            // el envío ya se cerró
        }
    }

    private static void varint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7FL) != 0) {
            o.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        o.write((int) v);
    }

    private static void varintField(ByteArrayOutputStream o, int field, long v) {
        varint(o, ((long) field << 3));
        varint(o, v);
    }

    private static void stringField(ByteArrayOutputStream o, int field, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        varint(o, ((long) field << 3) | 2);
        varint(o, b.length);
        o.write(b, 0, b.length);
    }
}
