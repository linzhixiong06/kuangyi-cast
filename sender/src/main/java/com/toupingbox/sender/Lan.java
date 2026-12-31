package com.toupingbox.sender;

import android.content.Context;
import android.net.*;
import android.net.wifi.WifiManager;
import java.io.*;
import java.net.*;
import java.util.*;
import org.json.JSONObject;

/** 局域网查找投影仪。优先绑定 Wi-Fi，这样开着 VPN 也能搜到。 */
final class Lan {
    static final class Device { String name, host; int port, http; }

    static Network wifi(Context c) {
        ConnectivityManager m = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network n : m.getAllNetworks()) {
            NetworkCapabilities k = m.getNetworkCapabilities(n);
            if (k != null && !k.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && (k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || k.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return n;
        }
        return null;
    }

    /** 先走 Wi-Fi，VPN 不许绕行时退回默认线路。 */
    static Socket connect(Context c, String host, int port, int ms) throws IOException {
        Network n = wifi(c);
        if (n != null) {
            Socket s = new Socket();
            try { n.bindSocket(s); s.connect(new InetSocketAddress(host, port), ms); return s; } catch (IOException e) { s.close(); }
        }
        Socket s = new Socket();
        try { s.connect(new InetSocketAddress(host, port), ms); return s; } catch (IOException e) { s.close(); throw e; }
    }

    static List<Device> search(Context c) {
        WifiManager.MulticastLock lock = ((WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE)).createMulticastLock("send");
        lock.acquire();
        Map<String, Device> out = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        try (DatagramSocket s = new DatagramSocket()) {
            Network n = wifi(c);
            if (n != null) try { n.bindSocket(s); } catch (IOException ignored) { }
            byte[] q = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n").getBytes("UTF-8");
            s.setSoTimeout(400);
            long end = System.currentTimeMillis() + 3500, ask = 0;
            byte[] b = new byte[4096];
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() > ask) { ask = System.currentTimeMillis() + 1000; s.send(new DatagramPacket(q, q.length, InetAddress.getByName("239.255.255.250"), 1900)); }
                DatagramPacket p = new DatagramPacket(b, b.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { continue; }
                String host = p.getAddress().getHostAddress();
                int port = 0;
                for (String l : new String(b, 0, p.getLength(), "UTF-8").split("\r\n"))
                    if (l.toLowerCase(Locale.US).startsWith("location:")) try { port = new URL(l.substring(9).trim()).getPort(); } catch (Exception ignored) { }
                if (port <= 0 || !seen.add(host + ":" + port)) continue;
                Device d = ask(c, host, port);
                if (d != null) out.put(d.name + d.host, d);
            }
        } catch (IOException ignored) {
        } finally { lock.release(); }
        return new ArrayList<>(out.values());
    }

    interface Progress { void at(int percent); }

    /** 把安装包传给投影仪，返回投影仪的答复。 */
    static String sendApk(Context c, Device d, android.net.Uri u, Progress p) throws Exception {
        long len = -1;
        try (android.content.res.AssetFileDescriptor a = c.getContentResolver().openAssetFileDescriptor(u, "r")) { if (a != null) len = a.getLength(); }
        if (len <= 0) throw new IOException("读不到这个文件");
        try (InputStream in = c.getContentResolver().openInputStream(u); Socket s = connect(c, d.host, d.http, 5000)) {
            s.setSoTimeout(60000);
            OutputStream o = s.getOutputStream();
            o.write(("POST /api/apk?name=a.apk HTTP/1.1\r\nHost: " + d.host + "\r\nX-Cast: 1\r\nContent-Type: application/octet-stream\r\nContent-Length: " + len + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            byte[] b = new byte[65536];
            long done = 0;
            int n, last = -1;
            while ((n = in.read(b)) > 0) {
                o.write(b, 0, n);
                done += n;
                int k = (int) (done * 100 / len);
                if (k != last) p.at(last = k);
            }
            o.flush();
            ByteArrayOutputStream r = new ByteArrayOutputStream();
            while ((n = s.getInputStream().read(b)) > 0) r.write(b, 0, n);
            String t = r.toString("UTF-8");
            int i = t.indexOf("\r\n\r\n");
            if (i < 0) throw new IOException("投影仪没有答复");
            if (t.startsWith("HTTP/1.1 404")) throw new IOException("投影仪上的狂医投屏版本太旧，请先更新到 2.0");
            return t.substring(i + 4);
        }
    }

    /** 向对方确认是不是“狂医投屏”，并取得镜像端口。 */
    static Device ask(Context c, String host, int port) {
        try (Socket s = connect(c, host, port, 2500)) {
            s.setSoTimeout(3000);
            s.getOutputStream().write(("GET /api/status HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = s.getInputStream().read(b)) > 0 && o.size() < 65536) o.write(b, 0, n);
            String t = o.toString("UTF-8");
            JSONObject j = new JSONObject(t.substring(t.indexOf("\r\n\r\n") + 4));
            if (!"TouPingBox".equals(j.optString("app")) || j.optInt("mirrorPort") == 0) return null;
            Device d = new Device();
            d.name = j.getString("name"); d.host = host; d.port = j.getInt("mirrorPort"); d.http = port;
            return d;
        } catch (Exception e) { return null; }
    }
}
