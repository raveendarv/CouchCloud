package io.freemytv;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.Properties;

/**
 * The keys and addresses of the services you connect (TMDB, Stremio, Radarr, Jellyfin…). config.properties gives the
 * first values; one set on the TV wins, an empty one included (it disconnects the service). In a file of its own and
 * not in SharedPreferences: the main process and :home both read it, and it is read again when the other changed it.
 * HomeView asks for them on every frame, so the file is only looked at every CHECK_MS. Never log a value.
 */
final class Keys {
    static final String FILE = "keys.properties";   // in getFilesDir()

    /** The home's keys, and those that are the profile's own (OWN): the first one's are in the home's file, as ever. */
    private static final Store HOME = new Store(), MINE = new Store();
    private static final java.util.List<String> OWN = java.util.Arrays.asList("stremio_auth_key", "jellyfin_url", "jellyfin_token", "jellyfin_user", "jellyfin_name");
    private static final long CHECK_MS = 2000;

    private Keys() {}

    static String tmdb() { return get("tmdb_key", Config.TMDB_KEY); }
    static String watchmode() { return get("watchmode_key", Config.WATCHMODE_KEY); }
    static String stremio() { return get("stremio_auth_key", People.first() ? Config.STREMIO_AUTH_KEY : ""); }
    static String radarrUrl() { return get("radarr_url", Config.RADARR_URL); }
    static String radarr() { return get("radarr_key", Config.RADARR_KEY); }
    static String prowlarrUrl() { return get("prowlarr_url", Config.PROWLARR_URL); }
    static String prowlarr() { return get("prowlarr_key", Config.PROWLARR_KEY); }
    static String qbittorrentUrl() { return get("qbittorrent_url", Config.QBITTORRENT_URL); }
    static String jellyfinUrl() { return get("jellyfin_url", Config.JELLYFIN_URL); }
    /** The signed-in user's token, id and name: from Jellyfin itself, never typed. */
    static String jellyfin() { return get("jellyfin_token", ""); }
    static String jellyfinUser() { return get("jellyfin_user", ""); }
    static String jellyfinName() { return get("jellyfin_name", ""); }

    private static Store store(String name) { return OWN.contains(name) && !People.first() ? MINE : HOME; }

    private static File dir(Store s) { return s == MINE ? People.dir(Prefs.context()) : Prefs.context().getFilesDir(); }

    private static synchronized String get(String name, String first) {
        if (Prefs.context() == null) return first.trim();
        Store s = store(name);
        long now = android.os.SystemClock.uptimeMillis();
        if (!s.checked || now - s.checkedAt >= CHECK_MS) {
            s.checked = true;
            s.checkedAt = now;
            s.read(new File(dir(s), FILE));
        }
        return s.set.getProperty(name, first).trim();
    }

    /** A key another profile saved (deleting it), or "". */
    static synchronized String of(File dir, String name) {
        Store s = new Store();
        s.read(new File(dir, FILE));
        return s.set.getProperty(name, "");
    }

    /** The next look reads the files again if another process changed them. */
    static synchronized void reload() { HOME.checked = MINE.checked = false; }

    private static final class Store {
        Properties set = new Properties();
        long readAt = -1, readSize = -1, checkedAt;
        boolean checked;

        void read(File f) {
            long at = f.lastModified(), size = f.length();   // both 0 without a file
            if (at == readAt && size == readSize) return;
            Properties p = new Properties();
            if (size > 0) {
                try (InputStream in = new FileInputStream(f)) {
                    p.load(in);
                } catch (IOException | IllegalArgumentException e) {
                    AppLog.w("keys: can't read the file, using what was read before");
                    p = set;
                }
            }
            set = p;
            readAt = at;
            readSize = size;
        }
    }

    /** A connection to an address that comes from outside (an add-on, a picture): https, or http to one of your computers. */
    static HttpURLConnection open(String url) throws IOException {
        URL u = new URL(url);
        HomeNet.check(u, radarrUrl(), qbittorrentUrl(), jellyfinUrl());
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setInstanceFollowRedirects("https".equals(u.getProtocol()));   // from http, a redirect could lead anywhere
        return c;
    }

    /** Saves these names (as in config.properties, all in one file) over what is there, all or nothing. */
    static synchronized void save(Map<String, String> values) throws IOException {
        Store s = store(values.keySet().iterator().next());
        File dir = dir(s), part = new File(dir, "." + FILE), done = new File(dir, FILE);
        s.read(done);   // what is on disk now
        Properties p = new Properties();
        p.putAll(s.set);
        p.putAll(values);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        try (OutputStream out = new FileOutputStream(part)) {
            p.store(out, null);
        }
        if (!part.renameTo(done)) throw new IOException("can't save the keys");
        s.checked = false;
        s.readAt = -1;
        Prefs.version++;
        Prefs.changed();
    }
}
