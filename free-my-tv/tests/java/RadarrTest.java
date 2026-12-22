package io.freemytv;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Run by tools/test.sh: Radarr's client against a fake Radarr on 127.0.0.1. */
public class RadarrTest {
    private static int failures;

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    /** The fake: answers by "METHOD path" (no query), records every request. */
    static final class Fake {
        final HttpServer server;
        final Map<String, Object[]> routes = new HashMap<>();
        final List<String> seen = new CopyOnWriteArrayList<>();
        final List<String> bodies = new CopyOnWriteArrayList<>();
        final List<String> types = new CopyOnWriteArrayList<>();

        Fake() throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            server.createContext("/", ex -> {
                String line = ex.getRequestMethod() + " " + ex.getRequestURI();
                seen.add(line);
                types.add(String.valueOf(ex.getRequestHeaders().getFirst("Content-Type")));
                ByteArrayOutputStream in = new ByteArrayOutputStream();
                try (InputStream is = ex.getRequestBody()) {
                    byte[] b = new byte[1024];
                    int n;
                    while ((n = is.read(b)) > 0) in.write(b, 0, n);
                }
                bodies.add(new String(in.toByteArray(), StandardCharsets.UTF_8));
                int status;
                String body;
                if (!"k".equals(ex.getRequestHeaders().getFirst("X-Api-Key")) && !ex.getRequestURI().getPath().startsWith("/api/v2/")) {   // qBittorrent takes no key
                    status = 401;
                    body = "{\"error\":\"Unauthorized\"}";
                } else {
                    Object[] r = routes.get(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
                    status = r == null ? 404 : (Integer) r[0];
                    body = r == null ? "" : (String) r[1];
                    if (r != null && r.length > 2) ex.getResponseHeaders().set("Location", (String) r[2]);
                }
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
                if (out.length > 0) try (OutputStream os = ex.getResponseBody()) { os.write(out); }
                ex.close();
            });
            server.start();
        }

        void route(String key, int status, String body) {
            routes.put(key, new Object[] {status, body});
        }

        String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void stop() {
            server.stop(0);
        }
    }

    private static List<String> guids(Radarr.Result r) {
        List<String> g = new ArrayList<>();
        for (Releases.Row row : r.rows) g.add(row.guid);
        return g;
    }

    private static final String ORDER = "[magnet:?xt=urn:btih:ABC&dn=a\"b, g-A, g-F, g-D, g-C]";

    private static void check(String what, Radarr.Result r, int state, String message) {
        eq(state, r.state, what + ": state");
        eq(message, r.message, what + ": message");
        eq(true, r.rows != null && r.rows.isEmpty(), what + ": rows empty, not null");
    }

    private static void cancelSearch() throws Exception {
        Fake f = new Fake();
        try {
            CountDownLatch requested = new CountDownLatch(1);
            f.route("GET /api/v3/movie", 200, "[{\"id\":42}]");
            f.server.createContext("/api/v3/release", ex -> {
                if (!"k".equals(ex.getRequestHeaders().getFirst("X-Api-Key"))) {
                    ex.sendResponseHeaders(401, -1);
                    ex.close();
                } else {
                    requested.countDown();   // keep the exchange open without answering
                }
            });
            Radarr.Cancel cancel = new Radarr.Cancel();
            FutureTask<Radarr.Result> search = new FutureTask<>(
                () -> Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null, cancel));
            Thread worker = new Thread(search);
            worker.setDaemon(true);
            worker.start();
            if (!requested.await(5, TimeUnit.SECONDS)) {
                eq(true, false, "cancel search: release request reached the fake");
                return;
            }
            Thread closer = new Thread(cancel::cancel);
            closer.setDaemon(true);
            closer.start();
            try {
                check("cancel search", search.get(2, TimeUnit.SECONDS), Radarr.UNREACHABLE, "");
            } catch (TimeoutException e) {
                eq(true, false, "cancel search: returned within 2 s");
            }
            f.seen.clear();
            Radarr.Cancel beforeSearch = new Radarr.Cancel();
            beforeSearch.cancel();
            check("cancel before search", Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null, beforeSearch),
                Radarr.UNREACHABLE, "");
            eq(0, f.seen.size(), "cancel before search: no requests");
        } finally {
            f.stop();
        }
    }

    public static void main(String[] args) throws Exception {
        // In the library, with a file.
        final Fake lib = new Fake();
        Fake f = lib;
        f.route("GET /api/v3/movie", 200, "[{\"id\":42,\"hasFile\":true}]");
        f.route("GET /api/v3/release", 200, ReleasesTest.SAMPLE);
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger seenWhenAsked = new AtomicInteger(-1);
        Radarr.Result r = Radarr.search(f.base(), "k", 603, "The Matrix", 1999, () -> {
            asked.incrementAndGet();
            seenWhenAsked.set(lib.seen.size());
        });
        eq(Radarr.OK, r.state, "library: state");
        eq(true, r.hasFile, "library: hasFile");
        eq(ORDER, guids(r).toString(), "library: rows in order");
        List<String> want = new ArrayList<>();
        want.add("GET /api/v3/movie?tmdbId=603");
        want.add("GET /api/v3/release?movieId=42");
        eq(want, f.seen, "library: requests");
        eq(1, asked.get(), "library: asking ran once");
        eq(1, seenWhenAsked.get(), "library: asking ran before the release request");

        f.route("GET /api/v3/movie", 200, "[]");
        eq(java.util.Collections.emptyList(), Radarr.downloaded(f.base(), "k", 40), "downloads: an empty library is valid");
        f.route("GET /api/v3/movie", 503, "");
        try {
            Radarr.downloaded(f.base(), "k", 40);
            eq(true, false, "downloads: a failed request is not an empty library");
        } catch (IOException expected) {
            eq(true, expected.getMessage().contains("Radarr movie list request failed"), "downloads: report failure");
        }
        f.route("GET /api/v3/movie", 200, "[{\"id\":42,\"hasFile\":true}]");

        // Grab.
        f.seen.clear();
        f.bodies.clear();
        f.types.clear();
        f.route("POST /api/v3/release", 200, "{}");
        r = Radarr.grab(f.base(), "k", "g-A", 3);
        eq(Radarr.OK, r.state, "grab: state");
        eq("POST /api/v3/release", f.seen.get(0), "grab: request");
        eq("{\"guid\":\"g-A\",\"indexerId\":3}", f.bodies.get(0), "grab: body");
        eq("application/json", f.types.get(0), "grab: content type");
        f.route("POST /api/v3/release", 404, "{\"message\":\"Couldn't find requested release in cache, try searching again\"}");
        r = Radarr.grab(f.base(), "k", "g-A", 3);
        eq(Radarr.ERROR, r.state, "grab 404: state");
        eq("Couldn't find requested release in cache, try searching again", r.message, "grab 404: message");
        r = Radarr.grab(f.base(), "wrong", "g-A", 3);
        eq(Radarr.UNAUTHORIZED, r.state, "grab: wrong key");
        Fake target = new Fake();
        try {
            target.route("GET /redirected", 200, "{}");
            f.routes.put("POST /api/v3/release", new Object[] {301, "", target.base() + "/redirected"});
            check("grab 301", Radarr.grab(f.base(), "k", "g-A", 3), Radarr.ERROR, "HTTP 301");
            eq(0, target.seen.size(), "grab 301: requests to redirect target");
        } finally {
            target.stop();
        }

        // Trailing slash on the base.
        f.seen.clear();
        r = Radarr.search(f.base() + "/", "k", 603, "The Matrix", 1999, null);
        eq(Radarr.OK, r.state, "trailing slash: state");
        eq(want, f.seen, "trailing slash: requests");

        // Wrong key.
        r = Radarr.search(f.base(), "nope", 603, "The Matrix", 1999, null);
        check("wrong key", r, Radarr.UNAUTHORIZED, "");

        // Answers that are not what Radarr sends.
        f.route("GET /api/v3/release", 200, "<html>");
        check("html", Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null), Radarr.BAD_ANSWER, "");
        f.route("GET /api/v3/release", 200, "[" + " ".repeat((9 << 20) - 2) + "]");
        check("9 MB answer", Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null), Radarr.BAD_ANSWER, "");
        f.route("GET /api/v3/release", 500, "{\"message\":\"boom\"}");
        check("500 boom", Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null), Radarr.ERROR, "boom");
        f.route("GET /api/v3/release", 500, "");
        check("500 empty", Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null), Radarr.ERROR, "HTTP 500");
        f.stop();

        // Not in the library: added first.
        f = new Fake();
        f.route("GET /api/v3/movie", 200, "[]");
        f.route("GET /api/v3/rootfolder", 200, "[{\"id\":1,\"path\":\"D:\\\\Movies\"}]");
        f.route("GET /api/v3/qualityprofile", 200, "[{\"id\":4,\"name\":\"Any\"}]");
        f.route("POST /api/v3/movie", 201, "{\"id\":43}");
        f.route("GET /api/v3/release", 200, "[]");
        r = Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null, new Radarr.Cancel());
        eq(Radarr.OK, r.state, "add: state");
        eq(false, r.hasFile, "add: hasFile");
        want = new ArrayList<>();
        want.add("GET /api/v3/movie?tmdbId=603");
        want.add("GET /api/v3/rootfolder");
        want.add("GET /api/v3/qualityprofile");
        want.add("POST /api/v3/movie");
        want.add("GET /api/v3/release?movieId=43");
        eq(want, f.seen, "add: requests");
        eq(Releases.addMovieBody("The Matrix", 1999, 603, 4, "D:\\Movies"), f.bodies.get(3), "add: body");
        eq("application/json", f.types.get(3), "add: content type");
        f.stop();

        // No root folder: nothing is added.
        f = new Fake();
        f.route("GET /api/v3/movie", 200, "[]");
        f.route("GET /api/v3/rootfolder", 200, "[]");
        f.route("GET /api/v3/qualityprofile", 200, "[{\"id\":4}]");
        check("no root folder", Radarr.search(f.base(), "k", 603, "The Matrix", 1999, null), Radarr.NOT_SET_UP, "");
        for (String s : f.seen) eq(false, s.startsWith("POST"), "no root folder: no POST (" + s + ")");
        f.stop();

        // Connected Services: an address and a key are tried before they are saved.
        f = new Fake();
        f.route("GET /api/v3/system/status", 200, "{\"appName\":\"Radarr\",\"version\":\"5.1\"}");
        f.route("GET /api/v2/app/version", 200, "v5.0.2");
        eq(Radarr.OK, Radarr.check(f.base() + "/", "k"), "check: Radarr");
        eq(Radarr.UNAUTHORIZED, Radarr.check(f.base(), "wrong"), "check: wrong key");
        eq(Radarr.OK, Radarr.checkQbittorrent(f.base()), "check: qBittorrent");
        eq(Radarr.UNAUTHORIZED, Radarr.checkJellyfin(f.base(), "k"), "check: Jellyfin refuses");   // the fake wants Radarr's header
        f.route("GET /api/v3/system/status", 200, "{\"appName\":\"Sonarr\"}");
        f.route("GET /api/v2/app/version", 200, "<html>");
        eq(Radarr.BAD_ANSWER, Radarr.check(f.base(), "k"), "check: Sonarr isn't Radarr");
        eq(Radarr.BAD_ANSWER, Radarr.checkQbittorrent(f.base()), "check: a web page isn't qBittorrent");
        f.route("GET /api/v2/app/version", 403, "Forbidden");
        eq(Radarr.UNAUTHORIZED, Radarr.checkQbittorrent(f.base()), "check: qBittorrent wants a password");
        f.server.createContext("/System/Info", ex -> {
            boolean ok = "MediaBrowser Token=\"j\"".equals(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] out = "{\"ProductName\":\"Jellyfin Server\",\"Version\":\"10.10.0\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(ok ? 200 : 401, ok ? out.length : -1);
            if (ok) ex.getResponseBody().write(out);
            ex.close();
        });
        eq(Radarr.OK, Radarr.checkJellyfin(f.base(), "j"), "check: Jellyfin");
        f.stop();

        // Nobody listens.
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        check("closed port", Radarr.search("http://127.0.0.1:" + port, "k", 603, "The Matrix", 1999, null), Radarr.UNREACHABLE, "");
        check("not a URL", Radarr.search("garbage", "k", 603, "The Matrix", 1999, null), Radarr.UNREACHABLE, "");
        eq(Radarr.UNREACHABLE, Radarr.grab("http://127.0.0.1:" + port, "k", "g", 1).state, "grab: closed port");
        cancelSearch();

        // A download that left the queue and was imported is stopped in qBittorrent; one that only left it is not.
        Fake q = new Fake();
        String hash = "7da52d54ab7da52d54ab7da52d54ab7da52d54ab";
        Downloads.Item was = new Downloads.Item();
        was.id = 1;
        was.tmdbId = 603;
        was.hash = hash;
        List<Downloads.Item> before = new ArrayList<>();
        before.add(was);
        q.route("GET /api/v3/queue", 200, "{\"records\":[]}");
        q.route("GET /api/v3/movie", 200, "[{\"id\":42,\"hasFile\":true}]");
        q.route("GET /api/v3/history/movie", 200, "[{\"eventType\":\"downloadFolderImported\",\"downloadId\":\"" + hash.toUpperCase() + "\"}]");
        q.route("POST /api/v2/torrents/stop", 200, "");
        r = Radarr.queue(q.base(), "k", q.base(), before);
        eq(1, r.ready.size(), "queue: the imported download is ready");
        eq(1, r.stopped.size(), "queue: its torrent is stopped");
        eq("POST /api/v2/torrents/stop", q.seen.get(q.seen.size() - 1), "queue: the stop request");
        eq("hashes=" + hash, q.bodies.get(q.bodies.size() - 1), "queue: the stop request names the torrent");
        q.seen.clear();
        q.route("GET /api/v3/history/movie", 200, "[]");
        r = Radarr.queue(q.base(), "k", q.base(), before);
        eq(0, r.stopped.size(), "queue: a cancelled download is not stopped");
        eq(false, q.seen.contains("POST /api/v2/torrents/stop"), "queue: no stop request for it");
        q.stop();

        if (failures > 0) {
            System.out.println(failures + " failed");
            System.exit(1);
        }
        System.out.println("RadarrTest: ok");
    }
}
