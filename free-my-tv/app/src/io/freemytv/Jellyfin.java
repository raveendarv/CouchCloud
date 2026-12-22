package io.freemytv;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The calls to the user's Jellyfin (10.9 or newer). Synchronous, no android.*: call it from a background thread. The
 * key goes in the Authorization header alone (Jellyfin 12 turned X-Emby-Token and api_key off by default), never in
 * an address; no message here holds the address or the key.
 */
final class Jellyfin {
    private Jellyfin() {}

    static final int OK = 0, UNREACHABLE = 1, UNAUTHORIZED = 2, BAD_ANSWER = 3, ERROR = 4;
    /** Nearly always at home, and often asleep: a sleeping computer mustn't hold a thread for long. */
    private static final int CONNECT = 3000, READ = 10_000, MAX_JSON = 8 << 20, MAX_IMAGE = 12 << 20;
    private static final long OFF_NANOS = 60_000_000_000L;
    /** The picture of an item that has none: it never loads, and the card draws its plain one. */
    static final String NO_IMAGE = "/jf-none";

    static final class Failure extends IOException {
        final int state;

        Failure(int state, String message) {
            super("Jellyfin: " + message);
            this.state = state;
        }
    }

    static final class Item {
        String id = "", type = "", name = "";   // type: Movie, Series, Episode, Video
        String series;                 // an episode's series, else null
        int tmdb;                      // TMDB's number (an episode's own, not its series'), 0 = none
        int season, episode, year;     // 0 = unknown
        long position, duration;       // ms
        long playedAt;                 // when it was last played, epoch ms; 0 = never
        String poster;                 // an image path (isImage), or null
        String wide = NO_IMAGE;        // the same, 16:9 where the item has one
    }

    // MARK: - Signing in (Quick Connect: a code, approved where you are signed in already; no password here, and no API
    // key, which would read everybody's library)

    /** What the server answers to a sign-in just begun: the code to approve, and the secret that asks for the outcome. */
    static final class Code {
        final String code, secret;

        Code(String code, String secret) {
            this.code = code;
            this.secret = secret;
        }
    }

    /** Asks for a code; UNAUTHORIZED: Quick Connect is off there. `device`: this TV's id, one per profile. */
    static Code begin(String base, String device, String version) throws Failure {
        Map<?, ?> o = map(json(text(call(base, hello(device, version), "POST", "/QuickConnect/Initiate", null, "application/json", MAX_JSON))));
        Code c = new Code(str(o.get("Code")), str(o.get("Secret")));
        if (c.code.isEmpty() || c.secret.isEmpty()) throw new Failure(BAD_ANSWER, "no code");
        return c;
    }

    /** {token, user id, name} once somebody approved the code; null: not yet. ERROR: it ran out. */
    static String[] finish(String base, String device, String version, Code c) throws Failure {
        String auth = hello(device, version);
        if (!Boolean.TRUE.equals(map(json(text(call(base, auth, "GET", "/QuickConnect/Connect?secret=" + encode(c.secret), null, "application/json", MAX_JSON)))).get("Authenticated"))) return null;
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("Secret", c.secret);
        Map<?, ?> o = map(json(text(call(base, auth, "POST", "/Users/AuthenticateWithQuickConnect", SimklState.json(body), "application/json", MAX_JSON))));
        String token = str(o.get("AccessToken")), user = str(map(o.get("User")).get("Id"));
        if (token.isEmpty() || user.isEmpty()) throw new Failure(BAD_ANSWER, "no token");
        return new String[] {token, user, str(map(o.get("User")).get("Name"))};
    }

    /** The server forgets this token. */
    static void signOut(String base, String token) throws Failure {
        call(base, bearer(token), "POST", "/Sessions/Logout", null, "application/json", MAX_JSON);
    }

    private static String hello(String device, String version) {
        return "MediaBrowser Client=\"Free My TV\", Device=\"TV\", DeviceId=\"" + device + "\", Version=\"" + version + "\"";
    }

    private static String bearer(String token) {
        return "MediaBrowser Token=\"" + token.replace("\"", "") + "\"";
    }

    private static final String LIGHT = "&enableTotalRecordCount=false&imageTypeLimit=1&enableImageTypes=Primary,Backdrop,Thumb&fields=ProviderIds";

    /** The movies and series this user may see, the newest in the library first (a course is hundreds of videos: not those). */
    static List<Item> recent(String base, String key, String user, int max) throws Failure {
        return items(get(base, key, "/Items?userId=" + encode(user) + "&recursive=true&includeItemTypes=Movie,Series&collapseBoxSetItems=false"
            + "&sortBy=DateCreated&sortOrder=Descending&enableUserData=false&limit=" + max + LIGHT));
    }

    /** What this user stopped half way, the last played first. */
    static List<Item> resume(String base, String key, String user, int max) throws Failure {
        return items(get(base, key, "/UserItems/Resume?userId=" + encode(user) + "&mediaTypes=Video&limit=" + max + LIGHT));
    }

    /**
     * The id of a TMDB title in Jellyfin (its /Items, by name and year, matched as `Releases.jellyfinId` does), or
     * null: not there, not for this user ("": nobody signed in), not reachable, or the key refused. `kind`: "movie" or "tv".
     */
    static String find(String base, String key, String user, String kind, int tmdbId, String imdbId, String title, int year) {
        if (user.isEmpty()) return null;
        try {
            String path = "/Items?userId=" + encode(user) + "&recursive=true&includeItemTypes=" + ("tv".equals(kind) ? "Series" : "Movie") + "&fields=ProviderIds&limit=50&searchTerm=" + encode(title)
                + (year > 0 ? "&years=" + (year - 1) + "," + year + "," + (year + 1) : "");   // TMDB's year and the file's can differ by one
            return Releases.jellyfinId(get(base, key, path), tmdbId, imdbId, title);
        } catch (Failure | RuntimeException e) {
            return null;
        }
    }

    /**
     * Whether a media session of Jellyfin's app says nothing its list doesn't: from before the list was fetched, or
     * of a title in it (`names`: each film or series, and episode).
     */
    static boolean knows(String title, long at, List<String> names, long fetchedAt) {
        if (at <= fetchedAt) return true;
        for (String n : names) if (n != null && n.equalsIgnoreCase(title)) return true;
        return false;
    }

    // MARK: - Pictures

    /** One of our image paths ("/jf-<item>-<type>-<tag>"), which stand where TMDB's ("/abc.jpg") do. */
    static boolean isImage(String path) {
        return path != null && path.startsWith("/jf-");
    }

    private static String image(Object item, String type, Object tag) {
        String id = str(item), t = str(tag);
        return id.matches("[0-9A-Za-z]+") && t.matches("[0-9A-Za-z]+") ? "/jf-" + id + "-" + type + "-" + t : null;   // they become a file's name
    }

    /** Saves the picture, made `width` wide by the server, whole or not at all. Fails at once while the server is known to be off. */
    static void image(String base, String key, String path, int width, File to) throws IOException {
        String[] p = path.split("-");
        if (p.length != 4) throw new Failure(ERROR, "no picture");
        if (isOff(trim(base))) throw new Failure(UNREACHABLE, "off");
        byte[] picture = call(base, bearer(key), "GET", "/Items/" + p[1] + "/Images/" + p[2] + "?tag=" + p[3] + "&quality=90&maxWidth=" + width, null, "image/*", MAX_IMAGE);
        File part = new File(to.getPath() + ".part");
        try (OutputStream out = new FileOutputStream(part)) {
            out.write(picture);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        }
        if (!part.renameTo(to)) throw new IOException("couldn't save the picture");
    }

    private static volatile String offBase = "";   // the server that didn't answer, and when
    private static volatile long offAt;

    private static boolean isOff(String base) {
        return base.equals(offBase) && System.nanoTime() - offAt < OFF_NANOS;
    }

    // MARK: - Reading

    private static List<Item> items(String text) throws Failure {
        Object root = json(text), list = root instanceof Map ? ((Map<?, ?>) root).get("Items") : null;
        if (!(list instanceof List)) throw new Failure(BAD_ANSWER, "no items");
        List<Item> out = new ArrayList<>();
        for (Object o : (List<?>) list) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Item it = new Item();
            it.id = str(m.get("Id"));
            it.type = str(m.get("Type"));
            it.name = str(m.get("Name"));
            if (it.id.isEmpty() || it.name.isEmpty()) continue;
            it.series = m.get("SeriesName") instanceof String ? (String) m.get("SeriesName") : null;
            it.season = (int) num(m.get("ParentIndexNumber"));
            it.episode = (int) num(m.get("IndexNumber"));
            it.year = (int) num(m.get("ProductionYear"));
            it.duration = num(m.get("RunTimeTicks")) / 10_000;
            Map<?, ?> data = map(m.get("UserData")), tags = map(m.get("ImageTags"));
            it.position = num(data.get("PlaybackPositionTicks")) / 10_000;
            it.playedAt = date(str(data.get("LastPlayedDate")));
            try {
                it.tmdb = Math.max(0, Integer.parseInt(str(map(m.get("ProviderIds")).get("Tmdb")).trim()));
            } catch (NumberFormatException none) {
                it.tmdb = 0;
            }
            String primary = image(it.id, "Primary", tags.get("Primary"));
            if (it.type.equals("Movie") || it.type.equals("Series")) it.poster = primary;   // a video's is a frame of it, 16:9
            String[] wide = {image(it.id, "Backdrop", first(m.get("BackdropImageTags"))), image(m.get("ParentBackdropItemId"), "Backdrop", first(m.get("ParentBackdropImageTags"))),
                image(it.id, "Thumb", tags.get("Thumb")), image(m.get("ParentThumbItemId"), "Thumb", m.get("ParentThumbImageTag")), primary,
                image(m.get("SeriesId"), "Primary", m.get("SeriesPrimaryImageTag"))};
            for (int i = wide.length - 1; i >= 0; i--) if (wide[i] != null) it.wide = wide[i];
            out.add(it);
        }
        return out;
    }

    private static Object json(String text) throws Failure {
        try {
            return Releases.json(text);
        } catch (RuntimeException e) {
            throw new Failure(BAD_ANSWER, "unreadable answer");
        }
    }

    private static Map<?, ?> map(Object o) {
        return o instanceof Map ? (Map<?, ?>) o : java.util.Collections.emptyMap();
    }

    private static Object first(Object list) {
        return list instanceof List && !((List<?>) list).isEmpty() ? ((List<?>) list).get(0) : null;
    }

    private static String str(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static long num(Object o) {
        return o instanceof Double ? ((Double) o).longValue() : 0;
    }

    private static long date(String iso) {
        try {
            return Math.max(0, java.time.Instant.parse(iso).toEpochMilli());
        } catch (java.time.DateTimeException e) {
            return 0;
        }
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String trim(String base) {
        return base.trim().replaceAll("/+$", "");
    }

    private static String get(String base, String key, String path) throws Failure {
        return text(call(base, bearer(key), "GET", path, null, "application/json", MAX_JSON));
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] call(String base, String auth, String method, String path, String body, String accept, int max) throws Failure {
        String b = trim(base);
        if (!b.startsWith("http://") && !b.startsWith("https://")) throw new Failure(UNREACHABLE, "no address");
        HttpURLConnection c = null;
        try {
            URL url = new URL(b + path);
            HomeNet.check(url, b);
            c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);   // the key goes to this address alone
            c.setConnectTimeout(CONNECT);
            c.setReadTimeout(READ);
            c.setRequestMethod(method);
            c.setRequestProperty("Authorization", auth);
            c.setRequestProperty("Accept", accept);
            if (method.equals("POST")) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    if (body != null) out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            offBase = "";
            if (code == 401 || code == 403) throw new Failure(UNAUTHORIZED, "key refused");
            if (code == 204) return new byte[0];
            if (code != 200) throw new Failure(ERROR, "HTTP " + code);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] chunk = new byte[16384];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    if (out.size() + n > max) throw new Failure(BAD_ANSWER, "answer too long");
                    out.write(chunk, 0, n);
                }
            }
            return out.toByteArray();
        } catch (Failure e) {
            throw e;
        } catch (IOException e) {
            offAt = System.nanoTime();
            offBase = b;
            throw new Failure(UNREACHABLE, "doesn't answer");
        } catch (RuntimeException e) {   // an address or a key that can't be sent; its message would quote it
            throw new Failure(ERROR, "can't be asked");
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
