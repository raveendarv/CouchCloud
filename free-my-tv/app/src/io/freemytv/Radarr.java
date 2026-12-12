package io.freemytv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The calls to the user's Radarr (API v3). Synchronous, never throws, no android.*: call it from a background
 * thread. Nothing here is logged: the base address and the key are private.
 */
final class Radarr {
    private Radarr() {}

    static final int OK = 0, UNREACHABLE = 1, UNAUTHORIZED = 2, NOT_SET_UP = 3, BAD_ANSWER = 4, ERROR = 5;
    static final int MAX_ROWS = 60;

    private static final int MAX_BYTES = 8 << 20;
    private static final int READ = 15000, ADD_MOVIE = 30000, SEARCH = 150000, GRAB = 60000;

    static final class Result {
        int state = OK;
        String message = "";
        boolean hasFile;
        List<Releases.Row> rows = new ArrayList<>();
    }

    static final class Cancel {
        private boolean cancelled;
        private HttpURLConnection connection;

        synchronized void cancel() {
            if (cancelled) return;
            cancelled = true;
            if (connection != null) connection.disconnect();
        }

        private synchronized void check() throws Failure {
            if (cancelled) throw new Failure(UNREACHABLE, "");
        }

        private synchronized void attach(HttpURLConnection c) throws Failure {
            check();
            connection = c;
        }

        private synchronized void detach(HttpURLConnection c) {
            if (connection == c) connection = null;
        }
    }

    /** A failed call, ready to become the Result's state. */
    private static final class Failure extends Exception {
        final int state;

        Failure(int state, String message) {
            super(message);
            this.state = state;
        }
    }

    static Result search(String base, String key, int tmdbId, String title, int year, Runnable asking) {
        return search(base, key, tmdbId, title, year, asking, null);
    }

    static Result search(String base, String key, int tmdbId, String title, int year, Runnable asking, Cancel cancel) {
        Result r = new Result();
        try {
            String b = trim(base);
            int[] have = Releases.movie(call(b, key, "GET", "/api/v3/movie?tmdbId=" + tmdbId, null, READ, cancel));
            int id;
            if (have == null) {
                String path = Releases.firstPath(call(b, key, "GET", "/api/v3/rootfolder", null, READ, cancel));
                int profile = Releases.firstId(call(b, key, "GET", "/api/v3/qualityprofile", null, READ, cancel));
                if (path == null || profile < 0) throw new Failure(NOT_SET_UP, "");
                id = Releases.addedId(call(b, key, "POST", "/api/v3/movie", Releases.addMovieBody(title, year, tmdbId, profile, path), ADD_MOVIE, cancel));
            } else {
                id = have[0];
                r.hasFile = have[1] == 1;
            }
            if (id < 0) throw new Failure(BAD_ANSWER, "");
            if (asking != null) asking.run();
            r.rows = Releases.parse(call(b, key, "GET", "/api/v3/release?movieId=" + id, null, SEARCH, cancel), MAX_ROWS);
        } catch (Failure f) {
            fail(r, f);
        } catch (RuntimeException e) {
            fail(r, new Failure(BAD_ANSWER, ""));
        }
        return r;
    }

    static Result grab(String base, String key, String guid, int indexerId) {
        Result r = new Result();
        try {
            call(trim(base), key, "POST", "/api/v3/release", Releases.grabBody(guid, indexerId), GRAB, null);
        } catch (Failure f) {
            fail(r, f);
        } catch (RuntimeException e) {
            fail(r, new Failure(BAD_ANSWER, ""));
        }
        return r;
    }

    private static void fail(Result r, Failure f) {
        r.state = f.state;
        r.message = f.getMessage() == null ? "" : f.getMessage();
        r.hasFile = false;
        r.rows = new ArrayList<>();
    }

    private static String trim(String base) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }

    /** The text of a 2xx answer; anything else is a Failure. */
    private static String call(String base, String key, String method, String path, String body, int readTimeout, Cancel cancel) throws Failure {
        if (!base.startsWith("http://") && !base.startsWith("https://")) throw new Failure(UNREACHABLE, "");
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + path).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(5000);
            c.setReadTimeout(readTimeout);
            c.setRequestMethod(method);
            c.setRequestProperty("X-Api-Key", key);
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
            }
            if (cancel != null) {
                cancel.attach(c);
                c.connect();
                cancel.check();   // disconnect may have raced with opening the socket
            }
            if (body != null) {
                c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code == 401 || code == 403) throw new Failure(UNAUTHORIZED, "");
            // The body of an error is in the error stream.
            InputStream stream = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = stream == null ? "" : read(stream);
            if (code < 200 || code >= 300) {
                String message = Releases.error(text);
                throw new Failure(ERROR, message != null ? message : "HTTP " + code);
            }
            return text;
        } catch (IOException e) {
            throw new Failure(UNREACHABLE, "");
        } finally {
            if (c != null) {
                if (cancel != null) cancel.detach(c);
                c.disconnect();
            }
        }
    }

    private static String read(InputStream in) throws IOException, Failure {
        try (InputStream is = in) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            int n;
            while ((n = is.read(chunk)) > 0) {
                if (buffer.size() + n > MAX_BYTES) throw new Failure(BAD_ANSWER, "");
                buffer.write(chunk, 0, n);
            }
            return buffer.toString(StandardCharsets.UTF_8.name());
        }
    }
}
