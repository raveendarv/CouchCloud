package io.freemytv;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URL;

/** Run by tools/test.sh. Only literal addresses: no name is looked up. */
public final class HomeNetTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static boolean allowed(String url, String... yours) {
        try {
            HomeNet.check(new URL(url), yours);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        for (String a : new String[] {"10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.0.9", "169.254.1.1", "127.0.0.1", "::1", "fe80::1", "fd12::1", "::ffff:192.168.0.9"}) {
            eq(true, HomeNet.isPrivate(InetAddress.getByName(a)), a);
        }
        for (String a : new String[] {"0.0.0.0", "8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.0.1", "100.64.0.1", "::", "2001:db8::1", "::ffff:8.8.8.8"}) {
            eq(false, HomeNet.isPrivate(InetAddress.getByName(a)), a);
        }

        String mine = "http://192.168.0.9:7878/radarr";
        eq(true, allowed("https://example.com/x"), "https: anywhere");
        eq(true, allowed("http://192.168.0.9:7878/radarr/api", mine), "http: yours");
        eq(true, allowed("http://192.168.0.9:8080/", "", null, mine), "http: another port of your computer");
        eq(false, allowed("http://192.168.0.8/", mine), "http: at home, but not yours");
        eq(false, allowed("http://192.168.0.9/"), "http: nothing entered");
        eq(false, allowed("http://8.8.8.8/", "http://8.8.8.8/"), "http: entered, but public");
        eq(false, allowed("http://user@192.168.0.9/", mine), "http: a user name in it");
        eq(false, allowed("ftp://192.168.0.9/", mine), "neither http nor https");

        eq("http://192.168.0.9:7878", HomeNet.address(" 192.168.0.9:7878/ "), "http is assumed");
        eq("https://radarr.example.com/base", HomeNet.address("HTTPS://radarr.example.com/base/"), "https, with a base");
        eq("http://[fd12::1]:80", HomeNet.address("http://[fd12::1]:80"), "IPv6");
        for (String bad : new String[] {null, "", "http://", "ftp://192.168.0.9", "http://a b", "http://192.168.0.9@8.8.8.8", "http://192.168.0.9\\@8.8.8.8", "http://192.168.0.9/?x=1",
                "http://192.168.0.9/#x", "http://192.168.0.9:99999", "javascript:alert(1)", "http://192.168.0.9\r\nX: y"}) {
            eq(null, HomeNet.address(bad), "not an address: " + bad);
        }
        eq(HomeNet.OK, HomeNet.judge("http://192.168.0.9:7878"), "at home");
        eq(HomeNet.PUBLIC, HomeNet.judge("http://8.8.8.8:7878"), "plain http outside");
        eq(HomeNet.OK, HomeNet.judge("http://100.101.102.103:8096"), "over Tailscale");
        eq(HomeNet.PUBLIC, HomeNet.judge("http://100.128.0.1:8096"), "just past Tailscale's range");
        eq(HomeNet.OK, HomeNet.judge("https://8.8.8.8"), "https outside");
        eq(HomeNet.MALFORMED, HomeNet.judge(null), "nothing");
        eq(Radarr.UNREACHABLE, Radarr.check("http://8.8.8.8:7878", "k"), "Radarr's own calls refuse it, without asking");
        System.out.println("HomeNetTest: ok");
    }
}
