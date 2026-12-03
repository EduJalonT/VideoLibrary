package com.videolibrary.app;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Cliente mínimo de UPnP/DLNA: descubre servidores multimedia y explora su ContentDirectory. */
final class Upnp {

    static final class Server {
        String name = "Servidor multimedia";
        String location;
        String controlUrl;
        String iconUrl;
        String model;
    }

    static final class Item {
        boolean container;
        String id;
        String title;
        int childCount;
        String url;
        String thumb;
        long durationMs = -1;
        long size;
        boolean video;
    }

    /** Busca servidores multimedia en la red local (SSDP). */
    private static final String[] TARGETS = {"urn:schemas-upnp-org:device:MediaServer:1",
            "urn:schemas-upnp-org:service:ContentDirectory:1", "upnp:rootdevice", "ssdp:all"};

    /**
     * Busca servidores multimedia en la red local (SSDP). Pregunta por la interfaz Wi‑Fi de forma
     * explícita (si no, con datos móviles activos la consulta puede salir por la red equivocada),
     * repite la consulta varias veces y además escucha los anuncios NOTIFY de los servidores.
     */
    static List<Server> discover(Context ctx, int timeoutMs) {
        final Set<String> locations = java.util.Collections.synchronizedSet(new LinkedHashSet<>());
        WifiManager wifi = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        if (wifi != null) {
            lock = wifi.createMulticastLock("videolibrary-ssdp");
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        java.net.NetworkInterface nif = null;
        InetAddress local = null;
        try {
            for (java.net.NetworkInterface n : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || !n.supportsMulticast()) continue;
                String name = n.getName();
                for (InetAddress a : java.util.Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof java.net.Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (local == null || name.startsWith("wlan")) {
                        nif = n;
                        local = a;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        final InetAddress group;
        try {
            group = InetAddress.getByName("239.255.255.250");
        } catch (Exception e) {
            return new ArrayList<>();
        }
        // Escucha de anuncios NOTIFY en el puerto 1900
        final java.net.NetworkInterface fnif = nif;
        final long end = System.currentTimeMillis() + timeoutMs;
        Thread notifyThread = new Thread(() -> {
            try (MulticastSocket ms = new MulticastSocket(1900)) {
                if (fnif != null) ms.joinGroup(new java.net.InetSocketAddress(group, 1900), fnif);
                else ms.joinGroup(group);
                ms.setSoTimeout(400);
                byte[] buf = new byte[4096];
                while (System.currentTimeMillis() < end) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        ms.receive(p);
                    } catch (SocketTimeoutException e) {
                        continue;
                    }
                    collectLocation(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8), locations);
                }
            } catch (Exception ignored) {
            }
        });
        notifyThread.start();
        try (MulticastSocket sock = new MulticastSocket(new java.net.InetSocketAddress(local, 0))) {
            if (nif != null) sock.setNetworkInterface(nif);
            sock.setTimeToLive(4);
            sock.setSoTimeout(300);
            long nextSend = 0;
            int rounds = 0;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < end) {
                if (rounds < 3 && System.currentTimeMillis() >= nextSend) {
                    for (String st : TARGETS) {
                        byte[] b = msearch(st).getBytes(StandardCharsets.US_ASCII);
                        sock.send(new DatagramPacket(b, b.length, group, 1900));
                    }
                    rounds++;
                    nextSend = System.currentTimeMillis() + 1000;
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                collectLocation(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8), locations);
            }
        } catch (Exception ignored) {
        } finally {
            if (lock != null) lock.release();
        }
        try {
            notifyThread.join(1000);
        } catch (InterruptedException ignored) {
        }
        return describeAll(new ArrayList<>(locations));
    }

    private static String msearch(String st) {
        return "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n"
                + "MX: 2\r\nST: " + st + "\r\nUSER-AGENT: Android/14 UPnP/1.1 Videos/5.0\r\n\r\n";
    }

    private static void collectLocation(String resp, Set<String> out) {
        for (String line : resp.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("LOCATION")) {
                String loc = line.substring(c + 1).trim();
                if (loc.startsWith("http")) out.add(loc);
            }
        }
    }

    /** Lee las descripciones en paralelo y se queda solo con los que tienen ContentDirectory. */
    private static List<Server> describeAll(List<String> locations) {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        List<java.util.concurrent.Future<Server>> futures = new ArrayList<>();
        for (final String loc : locations) futures.add(pool.submit(() -> describe(loc)));
        List<Server> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (java.util.concurrent.Future<Server> f : futures) {
            try {
                Server s = f.get(8, java.util.concurrent.TimeUnit.SECONDS);
                if (s != null && s.controlUrl != null && seen.add(s.controlUrl)) out.add(s);
            } catch (Exception ignored) {
            }
        }
        pool.shutdownNow();
        return out;
    }

    /**
     * Añade un servidor a mano: acepta la URL de su descripción (http://…/description.xml) o solo la IP.
     * Con una IP pregunta por SSDP directamente a ese equipo y prueba rutas habituales
     * (MiniDLNA, Plex, Serviio, Universal Media Server, Kodi, Gerbera).
     */
    static List<Server> probe(String input) {
        input = input.trim();
        if (input.startsWith("http://") || input.startsWith("https://")) {
            Server s = describe(input);
            List<Server> l = new ArrayList<>();
            if (s != null && s.controlUrl != null) l.add(s);
            return l;
        }
        String host = input.replaceAll("[/\\s].*$", "");
        Set<String> locations = new LinkedHashSet<>();
        try (java.net.DatagramSocket ds = new java.net.DatagramSocket()) {
            ds.setSoTimeout(400);
            InetAddress addr = InetAddress.getByName(host.contains(":") ? host.substring(0, host.indexOf(':')) : host);
            for (int r = 0; r < 2; r++) {
                for (String st : TARGETS) {
                    byte[] b = msearch(st).replace("239.255.255.250", addr.getHostAddress())
                            .getBytes(StandardCharsets.US_ASCII);
                    ds.send(new DatagramPacket(b, b.length, addr, 1900));
                }
            }
            long end = System.currentTimeMillis() + 2500;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    ds.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                collectLocation(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8), locations);
            }
        } catch (Exception ignored) {
        }
        String[] guesses = {":8200/rootDesc.xml", ":32469/DeviceDescription.xml", ":8895/deviceDescription/0",
                ":5001/description/fetch", ":1044/upnp/devices/description.xml", ":49152/description.xml",
                ":49153/description.xml", ":50001/description.xml", ":8080/description.xml", ":9000/description.xml",
                ":9000/dev0/desc.xml", ":9000/TMSDeviceDescription.xml", ":2869/upnphost/udhisapi.dll"};
        if (!host.contains(":")) {
            // Aunque el equipo responda por SSDP (p. ej. un NAS), su servidor multimedia puede estar en otro puerto
            for (String g : guesses) locations.add("http://" + host + g);
        } else {
            locations.add("http://" + host + "/description.xml");
            locations.add("http://" + host + "/rootDesc.xml");
        }
        return describeAll(new ArrayList<>(locations));
    }

    /** Lee la descripción del dispositivo y localiza el servicio ContentDirectory. */
    static Server describe(String location) {
        try {
            String xml = httpGet(location);
            Server s = new Server();
            s.location = location;
            String base = location;
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(new StringReader(xml));
            String tag = null, serviceType = null, controlURL = null, iconUrl = null, iconMime = null;
            boolean inService = false, inIcon = false, nameSet = false;
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    tag = local(p.getName());
                    if ("service".equals(tag)) {
                        inService = true;
                        serviceType = null;
                        controlURL = null;
                    } else if ("icon".equals(tag)) {
                        inIcon = true;
                        iconMime = null;
                    }
                } else if (ev == XmlPullParser.TEXT && tag != null) {
                    String t = p.getText().trim();
                    if (t.isEmpty()) continue;
                    if ("URLBase".equals(tag)) base = t;
                    else if ("friendlyName".equals(tag) && !nameSet) {
                        s.name = t;
                        nameSet = true;
                    } else if ("modelName".equals(tag) && s.model == null) s.model = t;
                    else if (inService && "serviceType".equals(tag)) serviceType = t;
                    else if (inService && "controlURL".equals(tag)) controlURL = t;
                    else if (inIcon && "mimetype".equals(tag)) iconMime = t;
                    else if (inIcon && "url".equals(tag)) {
                        if (iconUrl == null || "image/png".equals(iconMime)) iconUrl = t;
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String name = local(p.getName());
                    if ("service".equals(name)) {
                        inService = false;
                        if (serviceType != null && serviceType.contains("ContentDirectory") && controlURL != null) {
                            s.controlUrl = resolve(base, controlURL);
                        }
                    } else if ("icon".equals(name)) {
                        inIcon = false;
                    }
                    tag = null;
                }
            }
            if (iconUrl != null) s.iconUrl = resolve(base, iconUrl);
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    /** Lista el contenido de un contenedor (paginado). */
    static List<Item> browse(String controlUrl, String objectId) throws Exception {
        List<Item> out = new ArrayList<>();
        int start = 0;
        final int page = 200;
        for (int guard = 0; guard < 50; guard++) {
            String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                    + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                    + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                    + "<u:Browse xmlns:u=\"urn:schemas-upnp-org:service:ContentDirectory:1\">"
                    + "<ObjectID>" + escape(objectId) + "</ObjectID>"
                    + "<BrowseFlag>BrowseDirectChildren</BrowseFlag>"
                    + "<Filter>*</Filter><StartingIndex>" + start + "</StartingIndex>"
                    + "<RequestedCount>" + page + "</RequestedCount><SortCriteria></SortCriteria>"
                    + "</u:Browse></s:Body></s:Envelope>";
            String resp = httpPost(controlUrl, body,
                    "\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\"");
            String result = null;
            int returned = 0, total = 0;
            XmlPullParser p = Xml.newPullParser();
            p.setInput(new StringReader(resp));
            String tag = null;
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) tag = local(p.getName());
                else if (ev == XmlPullParser.TEXT && tag != null) {
                    if ("Result".equals(tag)) result = (result == null ? "" : result) + p.getText();
                    else if ("NumberReturned".equals(tag)) returned = parseInt(p.getText());
                    else if ("TotalMatches".equals(tag)) total = parseInt(p.getText());
                } else if (ev == XmlPullParser.END_TAG) tag = null;
            }
            if (result != null) parseDidl(result, out);
            start += returned;
            if (returned == 0 || start >= total) break;
        }
        return out;
    }

    private static void parseDidl(String didl, List<Item> out) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        p.setInput(new StringReader(didl));
        Item cur = null;
        String tag = null;
        String resProtocol = null, resDuration = null, resSize = null;
        boolean bestResIsVideo = false;
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                tag = local(p.getName());
                if ("container".equals(tag) || "item".equals(tag)) {
                    cur = new Item();
                    cur.container = "container".equals(tag);
                    cur.id = p.getAttributeValue(null, "id");
                    cur.childCount = parseInt(p.getAttributeValue(null, "childCount"));
                    bestResIsVideo = false;
                } else if ("res".equals(tag) && cur != null) {
                    resProtocol = p.getAttributeValue(null, "protocolInfo");
                    resDuration = p.getAttributeValue(null, "duration");
                    resSize = p.getAttributeValue(null, "size");
                }
            } else if (ev == XmlPullParser.TEXT && tag != null && cur != null) {
                String t = p.getText().trim();
                if (t.isEmpty()) continue;
                if ("title".equals(tag)) cur.title = t;
                else if ("class".equals(tag)) cur.video = t.contains("videoItem");
                else if ("albumArtURI".equals(tag) && cur.thumb == null) cur.thumb = t;
                else if ("res".equals(tag)) {
                    boolean isVideo = resProtocol != null && resProtocol.toLowerCase(Locale.ROOT).contains("video/");
                    boolean isImage = resProtocol != null && resProtocol.toLowerCase(Locale.ROOT).contains("image/");
                    if (isImage) {
                        if (cur.thumb == null) cur.thumb = t;
                    } else if (cur.url == null || (isVideo && !bestResIsVideo)) {
                        cur.url = t;
                        bestResIsVideo = isVideo;
                        if (resDuration != null) cur.durationMs = parseDuration(resDuration);
                        if (resSize != null) {
                            try {
                                cur.size = Long.parseLong(resSize);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            } else if (ev == XmlPullParser.END_TAG) {
                String name = local(p.getName());
                if (("container".equals(name) || "item".equals(name)) && cur != null) {
                    if (cur.title == null) cur.title = cur.id;
                    if (cur.container || (cur.video && cur.url != null)) out.add(cur);
                    cur = null;
                }
                tag = null;
            }
        }
    }

    private static long parseDuration(String d) {
        try {
            String[] parts = d.split(":");
            double s = 0;
            for (String part : parts) s = s * 60 + Double.parseDouble(part);
            return (long) (s * 1000);
        } catch (Exception e) {
            return -1;
        }
    }

    private static String local(String name) {
        if (name == null) return null;
        int c = name.indexOf(':');
        return c >= 0 ? name.substring(c + 1) : name;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String resolve(String base, String rel) {
        try {
            return new URL(new URL(base), rel).toString();
        } catch (Exception e) {
            return rel;
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(2500);
        c.setReadTimeout(5000);
        try (InputStream in = c.getInputStream()) {
            return read(in);
        } finally {
            c.disconnect();
        }
    }

    private static String httpPost(String url, String body, String soapAction) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(20000);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
        c.setRequestProperty("SOAPACTION", soapAction);
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        c.setFixedLengthStreamingMode(b.length);
        try (OutputStream os = c.getOutputStream()) {
            os.write(b);
        }
        try (InputStream in = c.getInputStream()) {
            return read(in);
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
