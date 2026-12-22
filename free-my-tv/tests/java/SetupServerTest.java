package io.freemytv;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Run by tools/test.sh: the setup page's server over real sockets on 127.0.0.1, its request parsing and its HTML. */
public final class SetupServerTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static String ask(int port, String request) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10_000);
            s.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = s.getInputStream();
            byte[] b = new byte[4096];
            try {
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            } catch (java.net.SocketException reset) {   // closed with some of the request unread: what came before counts
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String code(String answer) {
        return answer.length() < 12 ? "" : answer.substring(9, 12);
    }

    private static int refused(String head) throws IOException {
        try {
            SetupServer.Request.head(new ByteArrayInputStream(head.getBytes(StandardCharsets.ISO_8859_1)));
            return 0;
        } catch (SetupServer.Refused e) {
            return e.code;
        }
    }

    public static void main(String[] args) throws Exception {
        final List<Map<String, String>> posts = Collections.synchronizedList(new ArrayList<>());
        SetupServer server = new SetupServer(InetAddress.getByName("127.0.0.1"), new SetupServer.Page() {
            @Override public String html() { return "<p>the page \u00e9</p>"; }
            @Override public String post(Map<String, String> form) {
                posts.add(form);
                return "tmdb";
            }
        });
        String address = server.address(), rest = address.substring("http://".length());
        String host = rest.substring(0, rest.indexOf('/')), path = rest.substring(rest.indexOf('/'));
        int port = Integer.parseInt(host.substring(host.indexOf(':') + 1));
        String to = " HTTP/1.1\r\nHost: " + host + "\r\n";

        String page = ask(port, "GET " + path + to + "\r\n");
        eq("200", code(page), "the page");
        eq(true, page.endsWith("\r\n\r\n<p>the page \u00e9</p>"), "its text");
        for (String h : new String[] {"Cache-Control: no-store", "Referrer-Policy: no-referrer", "default-src 'none'", "nosniff"}) eq(true, page.contains(h), h);

        // Without the exact address there is nothing here.
        eq("404", code(ask(port, "GET /" + to + "\r\n")), "no token");
        eq("404", code(ask(port, "GET " + path.substring(0, path.length() - 1) + to + "\r\n")), "a shorter token");
        eq("404", code(ask(port, "GET /" + SetupServer.token() + to + "\r\n")), "another token");
        eq("404", code(ask(port, "GET " + path + "/x" + to + "\r\n")), "below it");
        eq("404", code(ask(port, "GET " + path + " HTTP/1.1\r\nHost: evil.example:" + port + "\r\n\r\n")), "DNS rebinding: another Host");
        eq("404", code(ask(port, "GET " + path + " HTTP/1.1\r\n\r\n")), "no Host");
        String form = "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: ";
        eq("404", code(ask(port, "POST /x" + to + form + "3\r\n\r\na=b")), "a form without the token");
        eq(0, posts.size(), "nothing was taken");

        String body = "service=tmdb&tmdb_key=a%2Bb+c%3D&empty=&%C3%A9=1";
        String answer = ask(port, "POST " + path + to + form + body.length() + "\r\n\r\n" + body);
        eq("303", code(answer), "a form");
        eq(true, answer.contains("\r\nLocation: " + path + "#tmdb\r\n"), "then the page again");
        eq("a+b c=", posts.get(0).get("tmdb_key"), "decoded");
        eq("", posts.get(0).get("empty"), "an empty field");
        eq("1", posts.get(0).get("\u00e9"), "UTF-8");

        String post = "POST " + path + to;
        eq("413", code(ask(port, post + form + (SetupServer.MAX_BODY + 1) + "\r\n\r\n")), "too long a form");
        eq("400", code(ask(port, post + form + "99999999999\r\n\r\n")), "an absurd length");
        eq("400", code(ask(port, post + form + "-1\r\n\r\n")), "a negative length");
        eq("400", code(ask(port, post + form + "5\r\n\r\na=%zz")), "bad encoding");
        eq("400", code(ask(port, post + form + "3\r\nTransfer-Encoding: chunked\r\n\r\na=b")), "chunked");
        eq("415", code(ask(port, post + "Content-Type: application/json\r\nContent-Length: 2\r\n\r\n{}")), "not a form");
        eq("405", code(ask(port, "DELETE " + path + to + "\r\n")), "another method");
        eq(1, posts.size(), "none of these was taken");

        StringBuilder big = new StringBuilder("GET / HTTP/1.1\r\nX: ");
        while (big.length() <= SetupServer.MAX_HEAD) big.append('a');
        eq(400, refused(big + "\r\n\r\n"), "headers too long");
        eq(400, refused("GET / HTTP/1.1\r\nHost: a\r\nHost: b\r\n\r\n"), "two Hosts");
        eq(400, refused("GET / HTTP/1.1\r\nHost : a\r\n\r\n"), "a space before the colon");
        eq(400, refused("GET / HTTP/1.1\r\nA: b\r\n c\r\n\r\n"), "a folded header");
        eq(400, refused("GET /\r\n\r\n"), "no version");
        eq(400, refused("GET / HTTP/1.1\r\nHost: a\r\n"), "cut short");
        eq(0, refused("GET / HTTP/1.1\r\nHost: a\r\n\r\n"), "a plain one");

        // Slow ones hold their places only for READ_MS, and more than MAX_CONNECTIONS aren't kept.
        List<Socket> idle = new ArrayList<>();
        for (int i = 0; i < SetupServer.MAX_CONNECTIONS; i++) {
            Socket s = new Socket("127.0.0.1", port);
            s.getOutputStream().write('G');
            idle.add(s);
        }
        Thread.sleep(300);
        eq("", code(ask(port, "GET " + path + to + "\r\n")), "one too many: closed");
        long started = System.currentTimeMillis();
        idle.get(0).setSoTimeout(SetupServer.READ_MS + 3000);
        byte[] b = new byte[12];
        int n = idle.get(0).getInputStream().read(b);
        eq("408", code(new String(b, 0, Math.max(0, n), StandardCharsets.ISO_8859_1)), "too slow");
        eq(true, System.currentTimeMillis() - started < SetupServer.READ_MS + 2000, "within its time");
        for (Socket s : idle) s.close();
        Thread.sleep(300);
        eq("200", code(ask(port, "GET " + path + to + "\r\n")), "room again");

        Socket before = new Socket("127.0.0.1", port);
        Thread.sleep(200);
        server.close();
        before.setSoTimeout(3000);
        int end;
        try { end = before.getInputStream().read(); } catch (java.net.SocketException reset) { end = -1; }
        eq(-1, end, "closing ends what is open");
        try {
            ask(port, "GET " + path + to + "\r\n");
            throw new AssertionError("closed: nobody listens");
        } catch (java.net.ConnectException expected) {
        }
        try {
            new SetupServer(InetAddress.getByName("0.0.0.0"), null);
            throw new AssertionError("every address of the TV: refused");
        } catch (IOException expected) {
        }

        String token = SetupServer.token();
        eq(true, token.matches("[0-9a-hjkmnp-tv-z]{26}"), "26 characters of 5 bits: 130 bits");
        eq(false, token.equals(SetupServer.token()), "a new one each time");

        // The page: every text escaped, only https links, no script.
        String x = "\"><script>'&";
        SetupPage.Service s = new SetupPage.Service(x, x, true, x).field(x, x, x);
        s.help = s.linkText = s.button = s.notice = x;
        s.link = "https://example.com/" + x;
        SetupPage.Service js = new SetupPage.Service("a", "A", false, "");
        js.link = "javascript:alert(1)";
        List<SetupPage.Service> all = new ArrayList<>();
        all.add(s);
        all.add(js);
        String html = SetupPage.html(x, x, x, x, all);
        eq(false, html.contains("<script"), "escaped");
        eq(false, html.contains("javascript:"), "https links only");
        eq("&quot;&gt;&lt;script&gt;&#39;&amp;", SetupPage.esc(x), "every special character");
        eq(false, html.replaceAll("href=\"https://example.com[^\"]*\"", "").contains("http"), "nothing from elsewhere");
        System.out.println("SetupServerTest: ok");
    }
}
