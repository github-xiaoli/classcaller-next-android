package com.xiaoli.xhzx.classcaller.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 网络小工具：本机局域网 IP、端口占用探测。 */
public final class NetUtil {

    private NetUtil() {
    }

    /** 本机所有「局域网 IPv4」（排除回环、链路本地），手机热点/校园网都能列出来。 */
    public static List<String> lanIps() {
        List<String> out = new ArrayList<String>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (nif == null || !nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()
                            && !addr.isLinkLocalAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && !out.contains(ip)) {
                            out.add(ip);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * 本机直连（非局域网、非热点）时，用默认路由的源地址更好；探测不到就退回第一个。
     */
    public static String primaryIp() {
        List<String> ips = lanIps();
        for (String ip : ips) {
            if (ip.startsWith("192.168.") || ip.startsWith("10.")) {
                return ip;
            }
        }
        for (String ip : ips) {
            if (ip.startsWith("172.")) {
                return ip;
            }
        }
        return ips.isEmpty() ? "127.0.0.1" : ips.get(0);
    }

    /** 端口能不能用（能 bind 就算能用）。 */
    public static boolean portFree(int port) {
        java.net.ServerSocket s = null;
        try {
            s = new java.net.ServerSocket();
            s.setReuseAddress(true);
            s.bind(new java.net.InetSocketAddress(port));
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 读 /proc/net/tcp，判断某个端口有没有被别的进程占着（排障用）。 */
    public static String portOwnerHint(int port) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(
                    new java.io.FileInputStream("/proc/net/tcp")));
            String line;
            String hexPort = String.format(java.util.Locale.US, ":%04X", port);
            while ((line = r.readLine()) != null) {
                if (line.contains(hexPort)) {
                    return "端口 " + port + " 已被占用";
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Exception ignored) {
                }
            }
        }
        return "";
    }
}
