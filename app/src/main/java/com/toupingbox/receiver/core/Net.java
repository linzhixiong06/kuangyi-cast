package com.toupingbox.receiver.core;

import java.net.*;
import java.util.*;

public final class Net {
    /** 可用的局域网 IPv4 接口（Wi-Fi、网线、热点），排除 VPN 和移动数据。 */
    public static Map<NetworkInterface, Inet4Address> lan() {
        Map<NetworkInterface, Inet4Address> out = new LinkedHashMap<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = n.getName();
                if (!n.isUp() || n.isLoopback() || name.startsWith("tun") || name.startsWith("ppp")
                        || name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) { out.put(n, (Inet4Address) a); break; }
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static String mainIp() {
        String first = null;
        for (Map.Entry<NetworkInterface, Inet4Address> e : lan().entrySet()) {
            String n = e.getKey().getName(), ip = e.getValue().getHostAddress();
            if (n.startsWith("wlan") || n.startsWith("eth")) return ip;
            if (first == null) first = ip;
        }
        return first;
    }

    /** 与对方通信时本机使用的地址，保证多网卡时回复的地址对方能访问。 */
    public static String localIpFor(InetAddress peer) {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(peer, 9);
            InetAddress a = s.getLocalAddress();
            if (a instanceof Inet4Address && !a.isAnyLocalAddress()) return a.getHostAddress();
        } catch (Exception ignored) { }
        return mainIp();
    }
}
