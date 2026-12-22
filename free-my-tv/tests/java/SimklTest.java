package io.freemytv;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Run by tools/test.sh: the sign-in, the tokens and the requests against a fake Simkl on 127.0.0.1. */
public final class SimklTest {
    private static int failures;

    static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    static class Clock extends Simkl.Time {
        long now = 1_800_000_000_000L;

        @Override synchronized long now() { return now; }

        @Override synchronized void sleep(long ms) { now += ms; }
    }

    interface Reply {
        /** {status, body, header, value…} */
        Object[] to(String line, String body, String bearer);
    }

    static final class Fake {
        final HttpServer server;
        final List<String> seen = new CopyOnWriteArrayList<>();   // "POST /path?query body"
        final AtomicInteger open = new AtomicInteger();
        volatile boolean overlap;
        volatile Reply reply;

        Fake(Reply reply) throws IOException {
            this.reply = reply;
            server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                return t;
            }));
            server.createContext("/", ex -> {
                if (open.incrementAndGet() > 1) overlap = true;
                try {
                    String body = Simkl.text(ex.getRequestBody()), line = ex.getRequestMethod() + " " + ex.getRequestURI();
                    seen.add(line + " " + body);
                    if (!line.contains("app-name=couchcloud-tv&app-version=1.1") || !"couchcloud-tv/1.1".equals(ex.getRequestHeaders().getFirst("User-Agent"))) {
                        eq("the app's name", line, "every request says who it is");
                    }
                    Object[] r = this.reply.to(line, body, ex.getRequestHeaders().getFirst("Authorization"));
                    for (int i = 2; i < r.length; i += 2) ex.getResponseHeaders().set((String) r[i], (String) r[i + 1]);
                    byte[] out = ((String) r[1]).getBytes(StandardCharsets.UTF_8);
                    open.decrementAndGet();
                    ex.sendResponseHeaders((Integer) r[0], out.length == 0 ? -1 : out.length);
                    if (out.length > 0) ex.getResponseBody().write(out);
                } finally {
                    ex.close();
                }
            });
            server.start();
        }

        String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

        int count(String part) {
            int n = 0;
            for (String s : seen) if (s.contains(part)) n++;
            return n;
        }
    }

    static Object[] error(int code, String error) { return new Object[] {code, "{\"error\":\"" + error + "\"}"}; }

    static Object[] tokens(String access, String scope) {
        return new Object[] {200, "{\"access_token\":\"" + access + "\",\"token_type\":\"Bearer\",\"expires_in\":604800,\"refresh_token\":\"simkl_rt_1\",\"scope\":\"" + scope + "\"}"};
    }

    static final String DEVICE = "{\"device_code\":\"dev-secret\",\"user_code\":\"BDWP-HQPK\",\"verification_uri\":\"https://simkl.com/pin\","
            + "\"verification_uri_complete\":\"https://simkl.com/pin?user_code=BDWP-HQPK\",\"expires_in\":900,\"interval\":5}";
    static final String RW = "media:read media:write";

    static File dir() throws IOException {
        File d = Files.createTempDirectory("simkl").toFile();
        d.deleteOnExit();
        return d;
    }

    static final List<String> LOG = new CopyOnWriteArrayList<>();

    static Simkl simkl(File dir, Fake f, Simkl.Time time) { return new Simkl(dir, "1.1", LOG::add, f.base(), time); }

    /** A signed-in TV whose access token is `access`. */
    static void signIn(File dir, String access, long expires) throws IOException {
        Simkl.write(new File(dir, Simkl.TOKEN_FILE), "{\"access\":\"" + access + "\",\"refresh\":\"simkl_rt_1\",\"scope\":\"" + RW + "\",\"grant\":\"g1\",\"expires\":" + expires + ",\"since\":1}");
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {   // another process of the app, started by processes()
            Simkl s = new Simkl(new File(args[1]), "1.1", x -> { }, args[0], new Simkl.Time());
            System.exit(s.call("GET", "/sync/activities", "", null, Simkl::text).ok() ? 0 : 1);
        }
        signsIn();
        waysOut();
        refreshes();
        refusedForGood();
        threads();
        processes();
        for (String l : LOG) if (l.contains("simkl_at") || l.contains("simkl_rt") || l.contains("dev-secret")) eq("no secrets", l, "the log");
        if (failures > 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("SimklTest: all passed");
        System.exit(0);
    }

    static void signsIn() throws IOException {
        Clock clock = new Clock();
        List<Long> polls = new ArrayList<>();
        Fake f = new Fake((line, body, bearer) -> {
            if (line.startsWith("POST /oauth2/device")) {
                eq("client_id=" + Simkl.CLIENT_ID + "&scope=media%3Aread+media%3Awrite", body, "asks for both rights");
                return new Object[] {200, DEVICE};
            }
            if (line.startsWith("POST /oauth2/revoke")) return new Object[] {200, ""};
            polls.add(clock.now());
            eq("client_id=" + Simkl.CLIENT_ID + "&grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code&device_code=dev-secret", body, "poll");
            switch (polls.size()) {
                case 1: return error(400, "authorization_pending");
                case 2: return error(400, "slow_down");
                case 3: return error(400, "authorization_pending");
                default: return tokens("simkl_at_1", RW);
            }
        });
        File dir = dir();
        Simkl s = simkl(dir, f, clock);
        eq(Simkl.State.NONE, s.state(), "before");
        Simkl.Device d = s.start();
        long start = clock.now();
        eq("BDWP-HQPK", d.userCode, "the code as it came");
        eq("https://simkl.com/pin?user_code=BDWP-HQPK", d.link, "the link for the QR code");
        eq(Simkl.Connect.CONNECTED, s.connect(d), "connected");
        eq("[5000, 10000, 20000, 30000]", gaps(polls, start), "every 5 s, 5 more after slow_down");
        eq(Simkl.State.READY, s.state(), "after");
        eq("simkl_at_1", s.token().access, "saved");
        File token = new File(dir, Simkl.TOKEN_FILE);
        eq("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(token.toPath())).replace("rw-r--r--", "readable by others"), "only ours to read");
        s.disconnect();
        eq(Simkl.State.NONE, s.state(), "disconnected");
        eq(true, f.seen.get(f.seen.size() - 1).endsWith("client_id=" + Simkl.CLIENT_ID + "&token=simkl_rt_1"), "Simkl told");
        f.server.stop(0);
        signIn(dir, "simkl_at_1", 0);
        s.disconnect();
        eq(Simkl.State.NONE, s.state(), "disconnected offline too");
    }

    private static String gaps(List<Long> at, long start) {
        List<Long> out = new ArrayList<>();
        for (long a : at) out.add((a - start) / 1000 * 1000);
        return out.toString();
    }

    static void waysOut() throws IOException {
        Object[][] cases = {
                {Simkl.Connect.EXPIRED, error(400, "authorization_pending"), "never allowed: ends by itself"},
                {Simkl.Connect.EXPIRED, error(400, "expired_token"), "the code is dead"},
                {Simkl.Connect.FAILED, error(401, "invalid_client"), "the app isn't known"},
                {Simkl.Connect.READ_ONLY, tokens("simkl_at_1", "media:read"), "read-only"},
                {Simkl.Connect.EXPIRED, error(503, "x"), "Simkl is down"},
        };
        for (Object[] c : cases) {
            Clock clock = new Clock();
            Fake f = new Fake((line, body, bearer) -> line.contains("/device") ? new Object[] {200, DEVICE} : line.contains("/revoke") ? new Object[] {200, ""} : (Object[]) c[1]);
            Simkl s = simkl(dir(), f, clock);
            Simkl.Device d = s.start();
            eq(c[0], s.connect(d), (String) c[2]);
            eq(true, clock.now() <= d.expiresAt + 1000, "within its time: " + c[2]);
            eq(Simkl.State.NONE, s.state(), "nothing saved: " + c[2]);
            eq(c[0] == Simkl.Connect.READ_ONLY ? 1 : 0, f.count("/revoke"), "undone: " + c[2]);
            f.server.stop(0);
        }
        Fake f = new Fake((line, body, bearer) -> line.contains("/device") ? new Object[] {200, DEVICE} : error(400, "authorization_pending"));
        Simkl s = simkl(dir(), f, new Clock());
        Simkl.Device d = s.start();
        d.cancel();
        eq(Simkl.Connect.CANCELLED, s.connect(d), "the screen closed");
        f.server.stop(0);
    }

    /** Takes `good` only; a refresh makes the next one. */
    static final class Tokens implements Reply {
        volatile String good = "simkl_at_1";
        final AtomicInteger refreshes = new AtomicInteger();
        volatile Object[] refusal;

        @Override public Object[] to(String line, String body, String bearer) {
            if (line.startsWith("POST /oauth2/token")) {
                eq("client_id=" + Simkl.CLIENT_ID + "&grant_type=refresh_token&refresh_token=simkl_rt_1", body, "refresh");
                if (refusal != null) return refusal;
                try { Thread.sleep(50); } catch (InterruptedException ignored) { }
                good = "simkl_at_" + (refreshes.incrementAndGet() + 1);
                return tokens(good, RW);
            }
            if (!("Bearer " + good).equals(bearer)) return new Object[] {401, "{\"error\":\"invalid_token\",\"code\":401}", "WWW-Authenticate", "Bearer realm=\"api.simkl.com\""};
            return new Object[] {200, "{}"};
        }
    }

    static void refreshes() throws IOException {
        Clock clock = new Clock();
        Tokens t = new Tokens();
        Fake f = new Fake(t);
        File dir = dir();
        Simkl s = simkl(dir, f, clock);
        signIn(dir, "simkl_at_1", clock.now() + 3 * 86_400_000L);
        eq(200, s.call("GET", "/sync/activities", "", null, Simkl::text).code, "a good token");
        eq(0, t.refreshes.get(), "isn't refreshed");
        clock.now += 5 * 86_400_000L / 2;
        eq(200, s.call("GET", "/sync/activities", "", null, Simkl::text).code, "half a day left");
        eq(1, t.refreshes.get(), "refreshed before it ends");
        eq("g1", s.token().grant, "still the same sign-in");
        t.good = "another";
        eq(200, s.call("POST", "/sync/history", "", "{}", Simkl::text).code, "a 401: refreshed, sent again");
        eq(2, t.refreshes.get(), "once");
        // Another process refreshed: its token is on disk.
        signIn(dir, "simkl_at_3", clock.now() + 6 * 86_400_000L);
        eq(200, s.call("GET", "/sync/activities", "", null, Simkl::text).code, "someone else's refresh");
        eq(2, t.refreshes.get(), "is taken over");
        // The refresh fails, the old token still works.
        signIn(dir, "simkl_at_3", clock.now() + 3600_000);
        t.refusal = error(500, "x");
        eq(200, s.call("GET", "/sync/activities", "", null, Simkl::text).code, "Simkl can't refresh now: the token has an hour left");
        eq(Simkl.State.READY, s.state(), "and stays");
        eq(true, f.seen.get(0).startsWith("GET /sync/activities?client_id=" + Simkl.CLIENT_ID + "&app-name="), "the client id in the address");
        f.server.stop(0);
    }

    static void refusedForGood() throws IOException {
        Clock clock = new Clock();
        Tokens t = new Tokens();
        t.good = "none";
        t.refusal = error(400, "invalid_grant");
        Fake f = new Fake(t);
        File dir = dir();
        Simkl s = simkl(dir, f, clock);
        signIn(dir, "simkl_at_1", clock.now() + 5 * 86_400_000L);
        eq("signed_out", s.call("GET", "/sync/activities", "", null, Simkl::text).error, "refused");
        eq(Simkl.State.SIGN_IN_AGAIN, s.state(), "sign in again");
        int n = f.seen.size();
        for (int i = 0; i < 5; i++) s.call("GET", "/sync/activities", "", null, Simkl::text);
        eq(n, f.seen.size(), "no request after that");
        f.reply = (line, body, bearer) -> error(403, "insufficient_scope");
        signIn(dir, "simkl_at_1", clock.now() + 5 * 86_400_000L);
        s.call("POST", "/sync/history", "", "{}", Simkl::text);
        eq(Simkl.State.SIGN_IN_AGAIN, s.state(), "a token that can't write: sign in again");
        f.server.stop(0);
    }

    static void threads() throws Exception {
        Clock clock = new Clock();
        Tokens t = new Tokens();
        t.good = "none";
        Fake f = new Fake(t);
        File dir = dir();
        signIn(dir, "simkl_at_1", clock.now() + 5 * 86_400_000L);
        List<Thread> all = new ArrayList<>();
        AtomicInteger ok = new AtomicInteger();
        for (int i = 0; i < 8; i++) {
            Simkl s = simkl(dir, f, clock);
            Thread th = new Thread(() -> {
                try {
                    if (s.call("GET", "/sync/activities", "", null, Simkl::text).ok()) ok.incrementAndGet();
                } catch (IOException e) {
                    eq("no exception", e, "threads");
                }
            });
            all.add(th);
            th.start();
        }
        for (Thread th : all) th.join();
        eq(8, ok.get(), "threads: all got through");
        eq(1, t.refreshes.get(), "threads: one refresh");
        eq(false, f.overlap, "threads: one request at a time");
        f.server.stop(0);
    }

    static void processes() throws Exception {
        Tokens t = new Tokens();
        t.good = "none";
        Fake f = new Fake(t);
        File dir = dir();
        signIn(dir, "simkl_at_1", System.currentTimeMillis() + 5 * 86_400_000L);
        List<Process> all = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            all.add(new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "-cp", System.getProperty("java.class.path"), "io.freemytv.SimklTest", f.base(), dir.getPath())
                    .inheritIO().start());
        }
        for (Process p : all) eq(0, p.waitFor(), "processes: got through");
        eq(1, t.refreshes.get(), "processes: one refresh");
        f.server.stop(0);
    }
}
