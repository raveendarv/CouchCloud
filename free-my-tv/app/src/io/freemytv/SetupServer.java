package io.freemytv;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The page the phone opens to connect services: one page at one address with a random token, on the TV's own home network
 * address, from the constructor to close(). It is plain http, so what it takes is limited and what it answers to anyone
 * without the address is 404. No android.*, and nothing here is logged: requests carry keys.
 */
final class SetupServer implements Closeable {
    interface Page {
        String html();
        /** Does what the form asks; returns the id of the part of the page to come back to. */
        String post(Map<String, String> form);
    }

    static final int MAX_HEAD = 8192, MAX_BODY = 16384, MAX_CONNECTIONS = 8, READ_MS = 5000;
    private static final String TOKEN_CHARS = "0123456789abcdefghjkmnpqrstvwxyz";   // no i, l, o or u: it may be typed by hand

    /** A refused request, with its HTTP code. */
    static final class Refused extends IOException {
        final int code;

        Refused(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    private final ServerSocket server;
    private final Page page;
    private final String host, path;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    SetupServer(InetAddress lan, Page page) throws IOException {
        if (!HomeNet.isPrivate(lan)) throw new IOException("not a home network address");
        this.page = page;
        server = new ServerSocket(0, MAX_CONNECTIONS, lan);
        host = lan.getHostAddress() + ":" + server.getLocalPort();
        path = "/" + token();
        Thread t = new Thread(this::accept, "setup-page");
        t.setDaemon(true);
        t.start();
    }

    /** What the phone opens. */
    String address() { return "http://" + host + path; }

    @Override public void close() {
        closed = true;
        close(server);
        for (Socket s : open) close(s);
    }

    private static void close(Closeable c) {
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }

    /** 130 random bits. */
    static String token() {
        SecureRandom random = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 26; i++) b.append(TOKEN_CHARS.charAt(random.nextInt(32)));
        return b.toString();
    }

    private void accept() {
        while (!closed) {
            Socket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                if (closed) return;
                try { Thread.sleep(100); } catch (InterruptedException stop) { return; }   // out of sockets, say: not in a tight loop
                continue;
            }
            if (open.size() >= MAX_CONNECTIONS || !HomeNet.isPrivate(s.getInetAddress())) {
                close(s);
                continue;
            }
            open.add(s);
            if (closed) close(s);
            Thread t = new Thread(() -> {
                try {
                    serve(s);
                } catch (IOException | RuntimeException ignored) {   // the phone went away: nothing to tell it
                } finally {
                    close(s);
                    open.remove(s);
                }
            }, "setup-request");
            t.setDaemon(true);
            t.start();
        }
    }

    private void serve(Socket s) throws IOException {
        InputStream in = new BufferedInputStream(new Timed(s, READ_MS));
        String body = "", extra = "";
        int code = 200;
        try {
            Request r = Request.head(in);
            if (!r.isFor(host, path)) throw new Refused(404);
            if (r.method.equals("POST")) {
                Map<String, String> form = r.form(in);
                String part;
                synchronized (page) { part = page.post(form); }   // one change at a time
                code = 303;   // a GET follows: reloading the page doesn't send the form again
                extra = "Location: " + path + "#" + part + "\r\n";
            } else if (r.method.equals("GET")) {
                body = page.html();
            } else {
                throw new Refused(405);
            }
        } catch (Refused e) {
            code = e.code;
        } catch (SocketTimeoutException e) {
            code = 408;
        }
        if (code >= 400) body = String.valueOf(code);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + (code < 300 ? "OK" : code < 400 ? "See Other" : "Refused") + "\r\n" + extra
                + "Content-Type: text/html; charset=utf-8\r\nContent-Length: " + bytes.length + "\r\nConnection: close\r\nCache-Control: no-store\r\n"
                // Nothing from elsewhere, and themoviedb.org never sees this page's address (the token is in it).
                + "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\n"
                + "Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n\r\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
        out.writeTo(s.getOutputStream());
        s.shutdownOutput();
    }

    /** One request: its line and headers first; the form is read only once isFor() said yes. */
    static final class Request {
        String method = "", path = "";
        final Map<String, String> headers = new HashMap<>();   // lower-case names

        static Request head(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            for (int end = 0; end < 4; ) {   // up to the empty line
                int b = in.read();
                if (b < 0 || buf.size() >= MAX_HEAD) throw new Refused(400);
                buf.write(b);
                end = b == (end % 2 == 0 ? '\r' : '\n') ? end + 1 : b == '\r' ? 1 : 0;
            }
            String[] lines = new String(buf.toByteArray(), StandardCharsets.ISO_8859_1).split("\r\n");
            String[] first = lines[0].split(" ", -1);
            if (first.length != 3 || !first[2].startsWith("HTTP/1.")) throw new Refused(400);
            Request r = new Request();
            r.method = first[0];
            r.path = first[1];
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                String name = colon < 0 ? "" : lines[i].substring(0, colon).toLowerCase(Locale.ROOT);
                // A repeated or folded header could mean one thing here and another elsewhere: no browser sends one we read.
                if (!name.matches("[!-~]+")) throw new Refused(400);
                if (r.headers.put(name, lines[i].substring(colon + 1).trim()) != null && (name.equals("host") || name.equals("content-length"))) throw new Refused(400);
            }
            return r;
        }

        /** Our address and nothing else. The Host too: a web page elsewhere can point its own name at the TV (DNS rebinding). */
        boolean isFor(String host, String secretPath) {
            return host.equals(headers.get("host"))
                    & MessageDigest.isEqual(secretPath.getBytes(StandardCharsets.UTF_8), path.getBytes(StandardCharsets.UTF_8));
        }

        Map<String, String> form(InputStream in) throws IOException {
            String type = headers.get("content-type"), size = headers.get("content-length");
            if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) throw new Refused(415);
            if (headers.containsKey("transfer-encoding") || size == null || !size.matches("[0-9]{1,9}")) throw new Refused(400);
            int length = Integer.parseInt(size);
            if (length > MAX_BODY) throw new Refused(413);
            byte[] body = new byte[length];
            for (int n = 0, got; n < length; n += got) {
                got = in.read(body, n, length - n);
                if (got < 0) throw new Refused(400);
            }
            Map<String, String> form = new HashMap<>();
            try {
                for (String pair : new String(body, StandardCharsets.ISO_8859_1).split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) form.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"), URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                }
            } catch (IllegalArgumentException e) {   // "%zz"
                throw new Refused(400);
            }
            return form;
        }
    }

    /** A whole request has READ_MS to arrive, however slowly its bytes drip in. */
    private static final class Timed extends InputStream {
        private final Socket socket;
        private final InputStream in;
        private final long until;

        Timed(Socket socket, int ms) throws IOException {
            this.socket = socket;
            in = socket.getInputStream();
            until = System.nanoTime() + ms * 1_000_000L;
        }

        private void left() throws IOException {
            long ms = (until - System.nanoTime()) / 1_000_000;
            if (ms <= 0) throw new SocketTimeoutException();
            socket.setSoTimeout((int) ms);
        }

        @Override public int read() throws IOException { left(); return in.read(); }
        @Override public int read(byte[] b, int off, int len) throws IOException { left(); return in.read(b, off, len); }
    }
}
