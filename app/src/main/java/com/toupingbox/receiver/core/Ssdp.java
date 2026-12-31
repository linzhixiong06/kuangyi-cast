package com.toupingbox.receiver.core;

import java.io.IOException;
import java.net.*;
import java.util.*;

/** SSDP：让手机能搜到本机。回应搜索，并定时主动广播。 */
public final class Ssdp {
    static final String SERVER = "Linux/4.4 UPnP/1.0 TouPingBox/1.0";
    private static final int PORT = 1900;
    private final String udn;
    private final int httpPort;
    private final InetAddress group;
    private volatile boolean running = true;
    private volatile MulticastSocket sock;
    private volatile String nets = "";

    public Ssdp(String udn, int httpPort) throws IOException {
        this.udn = udn;
        this.httpPort = httpPort;
        this.group = InetAddress.getByName("239.255.255.250");
    }

    public void start() {
        thread("ssdp-recv", new Runnable() { public void run() { receive(); } });
        thread("ssdp-notify", new Runnable() { public void run() { announce(); } });
    }

    public void stop() {
        running = false;
        final MulticastSocket s = sock;
        thread("ssdp-bye", new Runnable() { public void run() {
            broadcast(false);
            if (s != null) s.close();
        } });
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private String[] targets() {
        return new String[]{"upnp:rootdevice", udn, Dlna.DEVICE, Dlna.AVT, Dlna.RC, Dlna.CM};
    }

    private String usn(String t) { return t.equals(udn) ? udn : udn + "::" + t; }

    private void receive() {
        byte[] buf = new byte[4096];
        while (running) {
            try {
                MulticastSocket s = new MulticastSocket(null);
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(PORT));
                for (NetworkInterface n : Net.lan().keySet())
                    try { s.joinGroup(new InetSocketAddress(group, PORT), n); } catch (IOException ignored) { }
                sock = s;
                while (running && !s.isClosed()) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    final String msg = new String(p.getData(), 0, p.getLength(), "UTF-8");
                    if (!msg.startsWith("M-SEARCH")) continue;
                    String st = null;
                    for (String l : msg.split("\r?\n"))
                        if (l.toLowerCase(Locale.US).startsWith("st:")) st = l.substring(3).trim();
                    if (st != null) reply(st, p.getSocketAddress(), p.getAddress());
                }
            } catch (IOException e) {
                MulticastSocket s = sock;
                if (s != null) s.close();
                sleep(running ? 1000 : 0);
            }
        }
    }

    private void reply(final String st, final SocketAddress to, final InetAddress peer) {
        final List<String> hit = new ArrayList<>();
        for (String t : targets()) if (st.equals("ssdp:all") || st.equalsIgnoreCase(t)) hit.add(t);
        if (hit.isEmpty()) return;
        thread("ssdp-reply", new Runnable() { public void run() {
            try (DatagramSocket s = new DatagramSocket()) {
                String ip = Net.localIpFor(peer);
                // Wi-Fi 容易丢 UDP 包，回两遍
                for (int i = 0; i < 2; i++) {
                    for (String t : hit) {
                        byte[] b = ("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: http://" + ip + ":"
                                + httpPort + "/description.xml\r\nSERVER: " + SERVER + "\r\nST: " + t + "\r\nUSN: "
                                + usn(t) + "\r\nCONTENT-LENGTH: 0\r\n\r\n").getBytes("UTF-8");
                        s.send(new DatagramPacket(b, b.length, to));
                    }
                    Ssdp.sleep(120);
                }
            } catch (IOException ignored) { }
        } });
    }

    private void announce() {
        int tick = 0;
        while (running) {
            String now = Net.lan().values().toString();
            if (!now.equals(nets)) {           // 换了网络：重新加入组播并立即广播
                boolean first = nets.isEmpty();
                nets = now;
                tick = 0;
                if (!first && sock != null) sock.close();
            }
            if (tick < 3 || tick % 10 == 0) broadcast(true);
            tick++;
            sleep(3000);
        }
    }

    private void broadcast(boolean alive) {
        for (Map.Entry<NetworkInterface, Inet4Address> e : Net.lan().entrySet()) {
            try (MulticastSocket s = new MulticastSocket(new InetSocketAddress(e.getValue(), 0))) {
                s.setNetworkInterface(e.getKey());
                s.setTimeToLive(4);
                for (String t : targets()) {
                    String m = "NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
                            + (alive ? "CACHE-CONTROL: max-age=1800\r\nLOCATION: http://" + e.getValue().getHostAddress()
                            + ":" + httpPort + "/description.xml\r\nSERVER: " + SERVER + "\r\n" : "")
                            + "NT: " + t + "\r\nNTS: ssdp:" + (alive ? "alive" : "byebye") + "\r\nUSN: " + usn(t) + "\r\n\r\n";
                    byte[] b = m.getBytes("UTF-8");
                    s.send(new DatagramPacket(b, b.length, group, PORT));
                }
            } catch (IOException ignored) { }
        }
    }

    static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
