package com.jinxed.goldcrafter;

import java.net.InetAddress;
import java.net.Inet4Address;
import java.net.URI;

/** Token-free access is limited to a directly connected private IPv4 subnet or loopback. */
final class LanAccess {
    private LanAccess() {}
    static boolean privateV4(InetAddress a) {
        if (!(a instanceof Inet4Address)) return false;
        byte[] b = a.getAddress(); int x = b[0] & 255, y = b[1] & 255;
        return x == 10 || x == 172 && y >= 16 && y <= 31 || x == 192 && y == 168;
    }
    static boolean sameSubnet(InetAddress peer, InetAddress local, int prefix) {
        if (peer == null || local == null) return false;
        if (peer.isLoopbackAddress() && local.isLoopbackAddress()) return true;
        if (!privateV4(peer) || !privateV4(local) || prefix < 8 || prefix > 32) return false;
        byte[] a = peer.getAddress(), b = local.getAddress();
        for (int i = 0; i < 4; i++) {
            int bits = Math.min(8, Math.max(0, prefix - i * 8));
            int mask = bits == 0 ? 0 : (255 << (8 - bits)) & 255;
            if ((a[i] & mask) != (b[i] & mask)) return false;
        }
        return true;
    }
    /** Only a local authenticated Serve proxy can supply identity for remote HTTPS access. */
    static boolean serveProxy(InetAddress peer, InetAddress local, String login, String host, String origin, String fetchSite) {
        if (peer == null || local == null || !peer.isLoopbackAddress() || !local.isLoopbackAddress() ||
            login == null || login.isBlank() || host == null || "cross-site".equalsIgnoreCase(fetchSite)) return false;
        try {
            URI site = URI.create("https://" + host);
            String name = site.getHost();
            if (name == null || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".ts.net") ||
                site.getRawUserInfo() != null || (site.getPort() != -1 && site.getPort() != 443) ||
                !site.getRawPath().isEmpty() || site.getRawQuery() != null || site.getRawFragment() != null) return false;
            if (origin == null) return true;
            URI source = URI.create(origin);
            return "https".equalsIgnoreCase(source.getScheme()) && host.equalsIgnoreCase(source.getRawAuthority()) &&
                (source.getRawPath() == null || source.getRawPath().isEmpty()) && source.getRawQuery() == null && source.getRawFragment() == null;
        } catch (IllegalArgumentException e) { return false; }
    }
    static boolean sameOrigin(String host, String origin, String fetchSite, InetAddress local, int port) {
        if (host == null || local == null || "cross-site".equalsIgnoreCase(fetchSite)) return false;
        // Literal local hosts prevent DNS rebinding; never resolve the supplied Host header.
        String ip = local.getHostAddress();
        String address = ip.contains(":") ? "[" + ip + "]" : ip;
        String expected = address + (port == 80 ? "" : ":" + port);
        boolean validHost = host.equalsIgnoreCase(expected) ||
            local.isLoopbackAddress() && host.equalsIgnoreCase("localhost" + (port == 80 ? "" : ":" + port));
        if (!validHost) return false;
        if (origin == null) return true;
        try {
            URI uri = URI.create(origin);
            return "http".equalsIgnoreCase(uri.getScheme()) && host.equalsIgnoreCase(uri.getRawAuthority()) &&
                (uri.getRawPath() == null || uri.getRawPath().isEmpty()) && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (IllegalArgumentException e) { return false; }
    }
}
