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
 * The calls to the user's Radarr (API v3). Synchronous, no android.*: call it from a background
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
        List<Downloads.Item> items = new ArrayList<>();   // queue(): what is downloading or waiting to import
        List<Downloads.Item> ready = new ArrayList<>();   // queue(): what left the queue since `before` and is in the library now
        List<Downloads.Item> stopped = new ArrayList<>(); // queue(): those of `ready` whose torrent was stopped in qBittorrent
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

    /**
     * The download queue. `qbit` (qBittorrent's address, or "") adds speed and its own state; when it doesn't answer,
     * the queue is Radarr's alone. `before` is the last queue seen: what left it is looked up, and comes back in
     * `ready` when Radarr has its file. A download Radarr imported is stopped in qBittorrent (it doesn't go on seeding;
     * started again by hand, it stays started: it is only stopped once, as it leaves the queue).
     */
    static Result queue(String base, String key, String qbit, List<Downloads.Item> before) {
        Result r = new Result();
        try {
            String b = trim(base);
            r.items = Downloads.parse(call(b, key, "GET", "/api/v3/queue?includeMovie=true&pageSize=50", null, READ, null));
            StringBuilder hashes = new StringBuilder();
            for (Downloads.Item it : r.items) {
                if (isHash(it.hash)) hashes.append(hashes.length() > 0 ? "%7C" : "").append(it.hash);
            }
            if (!trim(qbit).isEmpty() && hashes.length() > 0) {
                try {
                    Downloads.merge(r.items, call(trim(qbit), "", "GET", "/api/v2/torrents/info?hashes=" + hashes, null, READ, null));
                } catch (Failure | RuntimeException e) {
                    // qBittorrent is an extra: without it there is no speed and no pause
                }
            }
            int checks = 0;
            for (Downloads.Item gone : Downloads.gone(before, r.items)) {
                if (gone.tmdbId <= 0 || checks++ >= 5) continue;
                int[] have = Releases.movie(call(b, key, "GET", "/api/v3/movie?tmdbId=" + gone.tmdbId, null, READ, null));
                if (have == null || have[1] != 1) continue;
                // a file alone isn't this download: an older file stays when a download is cancelled
                if (!isHash(gone.hash) || Releases.imported(call(b, key, "GET", "/api/v3/history/movie?movieId=" + have[0] + "&eventType=3", null, READ, null), gone.hash)) {
                    r.ready.add(gone);
                    if (isHash(gone.hash) && !trim(qbit).isEmpty()) {
                        try {
                            torrents(qbit, "stop", gone.hash, "");
                            r.stopped.add(gone);
                        } catch (Failure | RuntimeException e) {
                            // qBittorrent is an extra: it goes on seeding
                        }
                    }
                }
            }
        } catch (Failure f) {
            fail(r, f);
        } catch (RuntimeException e) {
            fail(r, new Failure(BAD_ANSWER, ""));
        }
        return r;
    }

    /** TMDB ids of the newest files, up to max; throws if the movie list cannot be read. */
    static List<Integer> downloaded(String base, String key, int max) throws IOException {
        try {
            return Releases.downloaded(call(trim(base), key, "GET", "/api/v3/movie", null, READ, null), max);
        } catch (Failure e) {
            throw new IOException("Radarr movie list request failed (state " + e.state + ")");
        } catch (RuntimeException e) {
            throw new IOException("Radarr returned an invalid movie list");
        }
    }

    /** Whether Radarr has the movie's file (Result.hasFile). */
    static Result library(String base, String key, int tmdbId) {
        Result r = new Result();
        try {
            int[] have = Releases.movie(call(trim(base), key, "GET", "/api/v3/movie?tmdbId=" + tmdbId, null, READ, null));
            r.hasFile = have != null && have[1] == 1;
        } catch (Failure f) {
            fail(r, f);
        } catch (RuntimeException e) {
            fail(r, new Failure(BAD_ANSWER, ""));
        }
        return r;
    }

    /**
     * Takes a download out of the queue. `deleteData`: Radarr also removes it, with what it downloaded, from the
     * download client. Otherwise the data stays, and qBittorrent (when `qbit` is set) is told to stop it first, so it
     * doesn't go on downloading unseen.
     */
    static Result remove(String base, String key, String qbit, Downloads.Item item, boolean deleteData) {
        Result r = new Result();
        try {
            if (!deleteData && !trim(qbit).isEmpty() && item.inClient && item.transferring()) torrents(qbit, "stop", item.hash, "");
            call(trim(base), key, "DELETE", "/api/v3/queue/" + item.id + "?removeFromClient=" + deleteData + "&blocklist=false", null, READ, null);
        } catch (Failure f) {
            fail(r, f);
        } catch (RuntimeException e) {
            fail(r, new Failure(BAD_ANSWER, ""));
        }
        return r;
    }

    /**
     * The id of the movie in Jellyfin (its /Items, by name and year, matched as `Releases.jellyfinId` does), or null: not there, not
     * reachable, or the key refused. `key` is an API key made in Jellyfin's dashboard.
     */
    static String jellyfinItem(String base, String key, int tmdbId, String imdbId, String title, int year) {
        try {
            String path = "/Items?recursive=true&includeItemTypes=Movie&fields=ProviderIds&limit=50&searchTerm=" + java.net.URLEncoder.encode(title, "UTF-8")
                + (year > 0 ? "&years=" + (year - 1) + "," + year + "," + (year + 1) : "");   // TMDB's year and the file's can differ by one
            return Releases.jellyfinId(call(trim(base), "MediaBrowser Token=\"" + key.replace("\"", "") + "\"", "GET", path, null, READ, null), tmdbId, imdbId, title);
        } catch (Failure | RuntimeException | java.io.UnsupportedEncodingException e) {
            return null;
        }
    }

    // MARK: - Connected Services: whether an address and a key work, before they are saved (a state: OK, UNAUTHORIZED…)

    static int check(String base, String key) {
        return check(base, key, "/api/v3/system/status", "appName", "Radarr");
    }

    static int checkJellyfin(String base, String key) {
        return check(base, "MediaBrowser Token=\"" + key.replace("\"", "") + "\"", "/System/Info", "ProductName", "Jellyfin");
    }

    /** qBittorrent lets this TV in without a password (or it says 403). */
    static int checkQbittorrent(String base) {
        try {
            return call(trim(base), "", "GET", "/api/v2/app/version", null, READ, null).trim().matches("v?[0-9][^\\s<]*") ? OK : BAD_ANSWER;
        } catch (Failure f) {
            return f.state;
        }
    }

    private static int check(String base, String key, String path, String field, String name) {
        try {
            Object o = Releases.json(call(trim(base), key, "GET", path, null, READ, null));
            return o instanceof java.util.Map && String.valueOf(((java.util.Map<?, ?>) o).get(field)).contains(name) ? OK : BAD_ANSWER;
        } catch (Failure f) {
            return f.state;
        } catch (RuntimeException e) {
            return BAD_ANSWER;
        }
    }

    static final int STOP = 0, START = 1, FORCE = 2;

    /** qBittorrent 5: stop (pause), start (resume) or start now, whatever the queue says. */
    static Result torrent(String qbit, String hash, int what) {
        Result r = new Result();
        try {
            if (what == FORCE) torrents(qbit, "setForceStart", hash, "&value=true");
            else torrents(qbit, what == STOP ? "stop" : "start", hash, "");
        } catch (Failure f) {
            fail(r, f);
        } catch (RuntimeException e) {
            fail(r, new Failure(BAD_ANSWER, ""));
        }
        return r;
    }

    // No Referer or Origin is sent: qBittorrent's CSRF check lets such a request through, and refuses a wrong one.
    private static void torrents(String qbit, String action, String hash, String more) throws Failure {
        if (!isHash(hash)) throw new Failure(ERROR, "");
        call(trim(qbit), "", "POST", "/api/v2/torrents/" + action, "hashes=" + hash + more, READ, null);
    }

    /** A torrent's info hash, v1 or v2, as Downloads keeps it (lower case). */
    private static boolean isHash(String hash) {
        return hash.matches("[0-9a-f]{40}|[0-9a-f]{64}");
    }

    private static void fail(Result r, Failure f) {
        r.state = f.state;
        r.message = f.getMessage() == null ? "" : f.getMessage();
        r.hasFile = false;
        r.rows = new ArrayList<>();
        r.items = new ArrayList<>();
        r.ready = new ArrayList<>();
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
            URL url = new URL(base + path);
            HomeNet.check(url, base);
            c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(5000);
            c.setReadTimeout(readTimeout);
            c.setRequestMethod(method);
            if (key.startsWith("MediaBrowser ")) c.setRequestProperty("Authorization", key);   // Jellyfin's way
            else if (!key.isEmpty()) c.setRequestProperty("X-Api-Key", key);   // qBittorrent has none: the home network is let in
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", body.startsWith("{") ? "application/json" : "application/x-www-form-urlencoded");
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
