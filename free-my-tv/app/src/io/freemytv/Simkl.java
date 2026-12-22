package io.freemytv;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Simkl's API (AUTH V2): the device sign-in, the tokens and the calls (SimklSync decides which). Synchronous, no
 * android.*: call it from a background thread. The tokens live in files/recs/simkl-token.json, which every process of
 * ours reads; Simkl keeps one access token alive per sign-in, so only one thread of one process refreshes at a time
 * and the others take what it saved. A token or a device code is never logged.
 */
final class Simkl {
    /** Public: it only names the app (registered as "TV, devices & command line", which has no secret). */
    static final String CLIENT_ID = "b1ecad8163181bfc0a722a69c07bdea81fae0e78e966511bf39f26cf02040249";
    static final String APP = "couchcloud-tv", BASE = "https://api.simkl.com", TOKEN_FILE = "simkl-token.json";
    private static final String SCOPE = "media:read media:write", WRITE = "media:write";
    private static final long DAY = 86_400_000L;
    /** The limits are 1 POST and 10 GETs a second. */
    static final long POST_GAP = 1100, GET_GAP = 200;
    private static final int MAX_TEXT = 4 << 20;

    /** The clock and the waits (the tests have their own). */
    static class Time {
        long now() { return System.currentTimeMillis(); }

        void sleep(long ms) throws IOException {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        }
    }

    /** SIGN_IN_AGAIN: Simkl refused the saved sign-in; nothing is sent until connect() makes another. */
    enum State { NONE, READY, SIGN_IN_AGAIN }

    static final class Token {
        String access = "", refresh = "", scope = "", grant = "";   // grant: ours, a new one at each sign-in
        long expires, since;
        boolean refused;
    }

    /** One sign-in under way: show userCode with `uri`, or `link` as a QR code, until expiresAt. */
    static final class Device {
        String userCode = "", uri = "", link = "";
        long expiresAt, interval;
        private String code = "";
        private volatile boolean cancelled;

        /** The screen closed: connect() returns within a second. */
        void cancel() { cancelled = true; }
    }

    /** READ_ONLY: allowed, but without the right to write (the sign-in was undone). FAILED: trying again won't help. */
    enum Connect { CONNECTED, EXPIRED, CANCELLED, READ_ONLY, FAILED }

    interface Body {
        Object read(InputStream in) throws IOException;
    }

    static final class Answer {
        int code, remaining = -1;   // remaining: the person's requests left today, all their apps together (-1: not said)
        String error = "";          // Simkl's own name for it
        long retryAfter;            // seconds; 0: not said
        Object value;               // what Body made of a 2xx

        boolean ok() { return code >= 200 && code < 300; }
    }

    final Time time;
    final File dir;
    private final String base, version;
    private final Consumer<String> log;

    /** `dir`: files/recs. `version`: the APK's versionName. */
    Simkl(File dir, String version, Consumer<String> log) {
        this(dir, version, log, BASE, new Time());
    }

    Simkl(File dir, String version, Consumer<String> log, String base, Time time) {
        this.dir = dir;
        this.version = version;
        this.log = log;
        this.base = base;
        this.time = time;
    }

    void log(String text) { log.accept("simkl: " + text); }

    // MARK: - Signing in

    State state() {
        Token t = token();
        return t == null ? State.NONE : t.refused ? State.SIGN_IN_AGAIN : State.READY;
    }

    Device start() throws IOException {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("scope", SCOPE);
        long asked = time.now();
        Answer a = oauth("/oauth2/device", form);
        Map<?, ?> o = map(a.value);
        Device d = new Device();
        d.code = text(o, "device_code");
        d.userCode = text(o, "user_code");
        d.uri = text(o, "verification_uri");
        d.link = text(o, "verification_uri_complete");
        if (!a.ok() || d.code.isEmpty() || d.userCode.isEmpty()) throw new IOException("no code: HTTP " + a.code + " " + a.error);
        d.interval = Math.max(1, number(o, "interval", 5)) * 1000;
        d.expiresAt = asked + Math.min(900, number(o, "expires_in", 900)) * 1000;
        return d;
    }

    /** Waits until the person allows it. Simkl never says they declined: the code's end is the only other way out. */
    Connect connect(Device d) throws IOException {
        long wait = d.interval;
        while (true) {
            for (long left = wait; left > 0; left -= 1000) {
                if (d.cancelled) return Connect.CANCELLED;
                if (time.now() >= d.expiresAt) return Connect.EXPIRED;
                time.sleep(Math.min(1000, left));
            }
            if (d.cancelled) return Connect.CANCELLED;
            if (time.now() >= d.expiresAt) return Connect.EXPIRED;
            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "urn:ietf:params:oauth:grant-type:device_code");
            form.put("device_code", d.code);
            Answer a;
            try {
                a = oauth("/oauth2/token", form);
            } catch (IOException e) {   // the line dropped: the code is still good
                wait += 5000;
                continue;
            }
            if (a.ok()) return connected(d, a);
            if (a.error.equals("slow_down") || a.code == 429 || a.code >= 500) wait += 5000;
            else if (a.error.equals("expired_token")) return Connect.EXPIRED;
            else if (!a.error.equals("authorization_pending")) {
                log("sign-in failed: HTTP " + a.code + " " + a.error);
                return Connect.FAILED;
            }
        }
    }

    private Connect connected(Device d, Answer a) throws IOException {
        Token t = new Token();
        if (!take(t, a)) return Connect.FAILED;
        // Closed while Simkl was answering, or read-only (a scope it doesn't know is dropped without an error).
        boolean write = (" " + t.scope.replace(',', ' ') + " ").contains(" " + WRITE + " ");
        if (d.cancelled || !write) {
            revoke(t);
            return d.cancelled ? Connect.CANCELLED : Connect.READ_ONLY;
        }
        t.since = time.now();
        t.grant = UUID.randomUUID().toString();
        locked(() -> {
            save(t);
            return null;
        });
        log("connected");
        return Connect.CONNECTED;
    }

    /** Forgets the sign-in here first, then tells Simkl; offline, only here (Simkl's own page can remove the app). */
    void disconnect() throws IOException {
        Token t = locked(() -> {
            Token was = token();
            File f = new File(dir, TOKEN_FILE);
            if (f.exists() && !f.delete()) throw new IOException("can't delete the sign-in");
            return was;
        });
        if (t != null) revoke(t);
        log("disconnected");
    }

    private void revoke(Token t) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("token", t.refresh);
        try {
            oauth("/oauth2/revoke", form);
        } catch (IOException e) {
            log("couldn't tell Simkl the sign-in ended");
        }
    }

    // MARK: - The tokens

    /** What is saved now, or null. */
    Token token() {
        File f = new File(dir, TOKEN_FILE);
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            Map<?, ?> o = map(Releases.json(text(in)));
            Token t = new Token();
            t.access = text(o, "access");
            t.refresh = text(o, "refresh");
            t.scope = text(o, "scope");
            t.grant = text(o, "grant");
            t.expires = number(o, "expires", 0);
            t.since = number(o, "since", 0);
            t.refused = Boolean.TRUE.equals(o.get("refused"));
            return t.refresh.isEmpty() ? null : t;
        } catch (IOException | RuntimeException e) {
            log("can't read the sign-in");   // not the exception: a parser's message could quote the file
            return null;
        }
    }

    private void save(Token t) throws IOException {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("access", t.access);
        o.put("refresh", t.refresh);
        o.put("scope", t.scope);
        o.put("grant", t.grant);
        o.put("expires", t.expires);
        o.put("since", t.since);
        o.put("refused", t.refused);
        write(new File(dir, TOKEN_FILE), SimklState.json(o));
    }

    /** The tokens of a 2xx answer into `t`. Simkl repeats the refresh token; one left out keeps the old. */
    private boolean take(Token t, Answer a) {
        Map<?, ?> o = map(a.value);
        if (text(o, "access_token").isEmpty()) return false;
        t.access = text(o, "access_token");
        if (!text(o, "refresh_token").isEmpty()) t.refresh = text(o, "refresh_token");
        if (!text(o, "scope").isEmpty()) t.scope = text(o, "scope");
        t.expires = time.now() + number(o, "expires_in", 7 * 86_400) * 1000;
        t.refused = false;
        return !t.refresh.isEmpty();
    }

    /** Another access token than `used`: the one someone else just saved, else a new one. Null: disconnected meanwhile. */
    private Token refresh(Token used) throws IOException {
        return locked(() -> {
            Token t = token();
            if (t == null || t.refused || !t.access.equals(used.access)) return t;
            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "refresh_token");
            form.put("refresh_token", t.refresh);
            Answer a = oauth("/oauth2/token", form);
            if (a.ok() && take(t, a)) {
                save(t);
            } else if (a.error.equals("invalid_grant")) {
                refuse(t);
            } else {
                throw new IOException("refresh: HTTP " + a.code + " " + a.error);
            }
            return t;
        });
    }

    private void refuse(Token t) throws IOException {
        t.refused = true;
        save(t);
        log("Simkl refused the sign-in: connect again");
    }

    private interface Work<T> {
        T run() throws IOException;
    }

    private static final Object TOKENS = new Object();

    /** One thread of one process at a time (a FileLock only keeps other processes out). */
    private <T> T locked(Work<T> work) throws IOException {
        synchronized (TOKENS) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            try (RandomAccessFile f = new RandomAccessFile(new File(dir, ".simkl-token.lock"), "rw"); FileLock ignored = f.getChannel().lock()) {
                return work.run();
            }
        }
    }

    // MARK: - Calls

    /** An API call for the person; 401 "signed_out" without a sign-in that works. `query`: "a=b&c=d" or "". */
    Answer call(String method, String path, String query, String json, Body body) throws IOException {
        Token t = token();
        if (t != null && !t.refused && t.expires - time.now() < DAY) {
            try {
                t = refresh(t);
            } catch (IOException e) {   // it may still work for a day; if not, the 401 below asks again
                log(String.valueOf(e.getMessage()));
            }
        }
        for (int attempt = 0; ; attempt++) {
            if (t == null || t.refused) {
                Answer a = new Answer();
                a.code = 401;
                a.error = "signed_out";
                return a;
            }
            Answer a = http(method, path, query, json, "application/json", t.access, body);
            if (a.code == 403 && a.error.equals("insufficient_scope")) {
                final Token no = t;
                locked(() -> {
                    Token now = token();
                    if (now != null && now.grant.equals(no.grant)) refuse(now);
                    return null;
                });
            }
            // user_token_required: the header was missing, not the token wrong.
            if (a.code != 401 || a.error.equals("user_token_required") || attempt > 0) return a;
            t = refresh(t);
        }
    }

    private Answer oauth(String path, Map<String, String> form) throws IOException {
        StringBuilder b = new StringBuilder("client_id=").append(CLIENT_ID);
        for (Map.Entry<String, String> e : form.entrySet()) b.append('&').append(e.getKey()).append('=').append(encode(e.getValue()));
        return http("POST", path, null, b.toString(), "application/x-www-form-urlencoded", null, in -> {
            String s = text(in);
            return s.trim().isEmpty() ? null : Releases.json(s);   // revoke answers nothing
        });
    }

    private static final Object WIRE = new Object();
    private static long postAt, getAt;

    /** One request at a time, spaced. `query` null: /oauth2, which takes the client id in its body. */
    private Answer http(String method, String path, String query, String send, String type, String bearer, Body body) throws IOException {
        synchronized (WIRE) {
            boolean post = method.equals("POST");
            long wait = (post ? postAt + POST_GAP : getAt + GET_GAP) - time.now();
            if (wait > 0) time.sleep(Math.min(wait, POST_GAP));   // capped: the clock may have been set back
            String url = base + path + "?" + (query == null ? "" : (query.isEmpty() ? "" : query + "&") + "client_id=" + CLIENT_ID + "&")
                    + "app-name=" + APP + "&app-version=" + encode(version);
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            try {
                c.setRequestMethod(method);
                c.setConnectTimeout(10_000);
                c.setReadTimeout(60_000);   // Simkl builds a whole library before its first byte
                c.setInstanceFollowRedirects(false);   // the token goes nowhere else
                c.setRequestProperty("Accept", "application/json");
                c.setRequestProperty("User-Agent", APP + "/" + version);
                if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
                if (send != null) {
                    byte[] bytes = send.getBytes(StandardCharsets.UTF_8);
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(bytes.length);
                    c.setRequestProperty("Content-Type", type);
                    c.getOutputStream().write(bytes);
                }
                Answer a = new Answer();
                a.code = c.getResponseCode();
                a.remaining = c.getHeaderFieldInt("X-RateLimit-Remaining", -1);
                a.retryAfter = Math.max(0, c.getHeaderFieldInt("Retry-After", 0));
                try {
                    if (a.ok()) {
                        try (InputStream in = c.getInputStream()) {
                            a.value = body == null ? null : body.read(in);
                        }
                    } else if (c.getErrorStream() != null) {
                        try (InputStream in = c.getErrorStream()) {
                            a.error = text(map(Releases.json(text(in))), "error");
                        }
                    }
                } catch (RuntimeException e) {   // not JSON: a proxy's or a hotspot's page
                    if (a.ok()) throw new IOException("a broken answer from " + path);
                }
                return a;
            } finally {
                c.disconnect();
                if (post) postAt = time.now();
                else getAt = time.now();
            }
        }
    }

    // MARK: - Small pieces, SimklSync's too

    static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    static String text(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) {
            if (out.size() + n > MAX_TEXT) throw new IOException("too long");
            out.write(b, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** All or nothing, and only ours to read. */
    static void write(File f, String text) throws IOException {
        File part = new File(f.getPath() + ".part");
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(part)) {
            //noinspection ResultOfMethodCallIgnored
            part.setReadable(false, false);
            //noinspection ResultOfMethodCallIgnored
            part.setReadable(true, true);
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!part.renameTo(f)) throw new IOException("can't save " + f.getName());
    }

    static Map<?, ?> map(Object o) {
        return o instanceof Map ? (Map<?, ?>) o : java.util.Collections.emptyMap();
    }

    static String text(Map<?, ?> o, String name) {
        Object v = o.get(name);
        return v instanceof String ? (String) v : "";
    }

    static long number(Map<?, ?> o, String name, long none) {
        Object v = o.get(name);
        return v instanceof Double ? ((Double) v).longValue() : none;
    }
}
