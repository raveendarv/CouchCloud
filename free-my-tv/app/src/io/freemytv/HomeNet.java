package io.freemytv;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;

/**
 * Plain http is for the computers at home, everything else is https. Android can't be told which addresses those are (you
 * type them on the TV), so the app allows http and this is the rule: every request to an address that isn't a fixed https
 * one goes through check(). No android.*; it may look a name up, so never on the UI thread.
 */
final class HomeNet {
    private HomeNet() {}

    /** An address of a home network (or of the TV itself): it never leaves the router. */
    static boolean isPrivate(InetAddress a) {
        if (a.isLoopbackAddress() || a.isLinkLocalAddress()) return true;   // 127/8 and ::1; 169.254/16 and fe80::/10
        byte[] b = a.getAddress();
        return b.length == 4 ? a.isSiteLocalAddress()   // 10/8, 172.16/12, 192.168/16
                : (b[0] & 0xFE) == 0xFC;   // fc00::/7
    }

    /** 100.64/10: Tailscale's own addresses, encrypted by it on the way (the README's way to watch away from home). */
    private static boolean isTailscale(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 4 && b[0] == 100 && (b[1] & 0xC0) == 64;
    }

    /** Throws unless it is https, or http to the host of one of these addresses (yours) with a private address. */
    static void check(URL url, String... yours) throws IOException {
        if ("https".equals(url.getProtocol())) return;
        boolean known = false;
        for (String y : yours) {
            if (y != null && !y.trim().isEmpty()) known |= !url.getHost().isEmpty() && url.getHost().equalsIgnoreCase(new URL(y.trim()).getHost());
        }
        if (!known || !"http".equals(url.getProtocol()) || url.getUserInfo() != null || !home(url.getHost())) {
            throw new IOException("plain http is only for your own home network");
        }
    }

    /** Every address of this name is private. (The connection looks the name up again, moments later, from Java's cache.) */
    private static boolean home(String host) throws IOException {
        for (InetAddress a : InetAddress.getAllByName(host)) if (!isPrivate(a) && !isTailscale(a)) return false;
        return true;
    }

    static final int OK = 0, MALFORMED = 1, NOT_FOUND = 2, PUBLIC = 3;

    /** An address as typed ("192.168.1.50:7878") → "http://192.168.1.50:7878"; null when it can't be one. */
    static String address(String typed) {
        String s = typed == null ? "" : typed.trim();
        if (s.isEmpty() || s.length() > 300) return null;
        if (!s.contains("://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        try {
            URI u = new URI(s);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (!(scheme.equals("http") || scheme.equals("https")) || u.getHost() == null || u.getRawUserInfo() != null
                    || u.getRawQuery() != null || u.getRawFragment() != null || u.getPort() == 0 || u.getPort() > 65535) return null;
            return scheme + s.substring(scheme.length());
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /** Whether an address may be saved: OK, MALFORMED, NOT_FOUND (no such name) or PUBLIC (plain http outside the home). */
    static int judge(String address) {
        if (address == null) return MALFORMED;
        try {
            URL u = new URL(address);
            return "https".equals(u.getProtocol()) || home(u.getHost()) ? OK : PUBLIC;
        } catch (java.net.UnknownHostException e) {
            return NOT_FOUND;
        } catch (IOException e) {
            return MALFORMED;
        }
    }
}
