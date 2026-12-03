package com.videolibrary.app;

import android.content.Context;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jcifs.CIFSContext;
import jcifs.SmbConstants;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbAuthException;
import jcifs.smb.SmbFile;

/** Acceso a carpetas compartidas de Windows / NAS / Samba (SMB1, SMB2 y SMB3) con jcifs-ng. */
final class Smb {

    static final class Host {
        String ip;
        String name;
    }

    static final class Item {
        String name;
        String url;
        boolean dir;
        boolean share;
        long size;
        long date;
    }

    /** Falta usuario/contraseña o son incorrectos. */
    static final class AuthRequired extends Exception {
        AuthRequired(String m) {
            super(m);
        }
    }

    private static BaseContext base;
    private static final Map<String, CIFSContext> contexts = new HashMap<>();

    static synchronized CIFSContext base() throws Exception {
        if (base == null) {
            Properties p = new Properties();
            p.setProperty("jcifs.smb.client.minVersion", "SMB1");
            p.setProperty("jcifs.smb.client.maxVersion", "SMB311");
            p.setProperty("jcifs.resolveOrder", "DNS,BCAST");
            p.setProperty("jcifs.netbios.soTimeout", "1200");
            p.setProperty("jcifs.netbios.retryCount", "1");
            p.setProperty("jcifs.smb.client.responseTimeout", "15000");
            p.setProperty("jcifs.smb.client.soTimeout", "35000");
            p.setProperty("jcifs.smb.client.connTimeout", "6000");
            p.setProperty("jcifs.smb.client.ipcSigningEnforced", "false");
            p.setProperty("jcifs.smb.client.dfs.disabled", "true");
            base = new BaseContext(new PropertyConfiguration(p));
        }
        return base;
    }

    static synchronized CIFSContext context(Db.SmbServer s) throws Exception {
        String key = s.host.toLowerCase(Locale.ROOT) + "|" + s.user + "|" + s.pass + "|" + s.domain + "|" + s.guest;
        CIFSContext c = contexts.get(key);
        if (c == null) {
            if (s.guest || s.user == null || s.user.isEmpty()) c = base().withGuestCrendentials();
            else c = base().withCredentials(new NtlmPasswordAuthenticator(
                    s.domain == null ? "" : s.domain, s.user, s.pass == null ? "" : s.pass));
            contexts.put(key, c);
        }
        return c;
    }

    /** Contexto para una URL smb:// según el servidor guardado de ese equipo (o invitado). */
    static CIFSContext contextFor(Context ctx, String url) throws Exception {
        String host = hostOf(url);
        Db.SmbServer s = Db.get(ctx).smbServerFor(host);
        if (s == null) {
            s = new Db.SmbServer();
            s.host = host;
            s.guest = true;
        }
        return context(s);
    }

    static String hostOf(String url) {
        String rest = url.substring("smb://".length());
        int slash = rest.indexOf('/');
        return slash >= 0 ? rest.substring(0, slash) : rest;
    }

    /** Lista un servidor (recursos compartidos) o una carpeta. */
    static List<Item> list(CIFSContext ctx, String url) throws Exception {
        if (!url.endsWith("/")) url += "/";
        List<Item> out = new ArrayList<>();
        SmbFile[] files;
        try {
            files = new SmbFile(url, ctx).listFiles();
        } catch (SmbAuthException e) {
            throw new AuthRequired(e.getMessage());
        } catch (jcifs.smb.SmbException e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if (m.contains("access") || m.contains("logon") || m.contains("password") || m.contains("denied"))
                throw new AuthRequired(e.getMessage());
            throw e;
        }
        for (SmbFile f : files) {
            try {
                String name = f.getName();
                if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                int type = f.getType();
                boolean share = type == SmbConstants.TYPE_SHARE;
                if (share && name.endsWith("$")) continue; // C$, ADMIN$, IPC$…
                if (type == SmbConstants.TYPE_PRINTER || type == SmbConstants.TYPE_NAMED_PIPE) continue;
                Item it = new Item();
                it.name = name;
                it.share = share;
                it.dir = share || f.isDirectory();
                it.url = f.getCanonicalPath();
                if (it.dir && !it.url.endsWith("/")) it.url += "/";
                if (!it.dir) {
                    it.size = f.length();
                    it.date = f.lastModified();
                } else if (!share) {
                    it.date = f.lastModified();
                }
                out.add(it);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** Busca en la red Wi‑Fi equipos con carpetas compartidas (puertos 445 / 139). */
    static List<Host> discover(int timeoutMs) {
        List<Host> out = new ArrayList<>();
        InetAddress local = wifiAddress();
        if (local == null) return out;
        byte[] a = local.getAddress();
        ExecutorService pool = Executors.newFixedThreadPool(64);
        List<Future<Host>> futures = new ArrayList<>();
        for (int i = 1; i < 255; i++) {
            if (i == (a[3] & 0xFF)) continue;
            final byte[] b = a.clone();
            b[3] = (byte) i;
            futures.add(pool.submit(() -> {
                InetAddress ip = InetAddress.getByAddress(b);
                if (!open(ip, 445, timeoutMs) && !open(ip, 139, timeoutMs)) return null;
                Host h = new Host();
                h.ip = ip.getHostAddress();
                h.name = nameOf(ip);
                return h;
            }));
        }
        for (Future<Host> f : futures) {
            try {
                Host h = f.get(timeoutMs + 4000L, TimeUnit.MILLISECONDS);
                if (h != null) out.add(h);
            } catch (Exception ignored) {
            }
        }
        pool.shutdownNow();
        return out;
    }

    private static boolean open(InetAddress ip, int port, int timeout) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeout);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String nameOf(InetAddress ip) {
        try {
            jcifs.NetbiosAddress[] all = base().getNameServiceClient().getNbtAllByAddress(ip.getHostAddress());
            if (all != null) {
                for (jcifs.NetbiosAddress n : all) {
                    if (!n.isGroupAddress(base()) && n.getName().getNameType() == 0x20) return n.getHostName();
                }
                for (jcifs.NetbiosAddress n : all) if (!n.isGroupAddress(base())) return n.getHostName();
            }
        } catch (Throwable ignored) {
        }
        try {
            String n = ip.getCanonicalHostName();
            if (n != null && !n.equals(ip.getHostAddress())) {
                int dot = n.indexOf('.');
                return dot > 0 ? n.substring(0, dot) : n;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static InetAddress wifiAddress() {
        InetAddress best = null;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (best == null || n.getName().startsWith("wlan") || n.getName().startsWith("eth")) best = a;
                }
            }
        } catch (Exception ignored) {
        }
        return best;
    }
}
