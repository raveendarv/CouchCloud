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

    private static Properties set = new Properties();
    private static long readAt = -1, readSize = -1, checkedAt;
    private static boolean checked;
    private static final long CHECK_MS = 2000;

    private Keys() {}

    static String tmdb() { return get("tmdb_key", Config.TMDB_KEY); }
    static String watchmode() { return get("watchmode_key", Config.WATCHMODE_KEY); }
    static String stremio() { return get("stremio_auth_key", Config.STREMIO_AUTH_KEY); }
    static String radarrUrl() { return get("radarr_url", Config.RADARR_URL); }
    static String radarr() { return get("radarr_key", Config.RADARR_KEY); }
    static String qbittorrentUrl() { return get("qbittorrent_url", Config.QBITTORRENT_URL); }
    static String jellyfinUrl() { return get("jellyfin_url", Config.JELLYFIN_URL); }
    static String jellyfin() { return get("jellyfin_key", Config.JELLYFIN_KEY); }

    private static synchronized String get(String name, String first) {
        if (Prefs.context() == null) return first.trim();
        long now = android.os.SystemClock.uptimeMillis();
        if (!checked || now - checkedAt >= CHECK_MS) {
            checked = true;
            checkedAt = now;
            read();
        }
        return set.getProperty(name, first).trim();
    }

    /** The next look reads the file again if another process changed it. */
    static synchronized void reload() { checked = false; }

    private static void read() {
        File f = new File(Prefs.context().getFilesDir(), FILE);
        long at = f.lastModified(), size = f.length();   // both 0 without a file
        if (at != readAt || size != readSize) {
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

    /** Saves these names (as in config.properties) over what is there, all or nothing. */
    static synchronized void save(Map<String, String> values) throws IOException {
        read();   // what is on disk now
        Properties p = new Properties();
        p.putAll(set);
        p.putAll(values);
        File dir = Prefs.context().getFilesDir(), part = new File(dir, "." + FILE), done = new File(dir, FILE);
        try (OutputStream out = new FileOutputStream(part)) {
            p.store(out, null);
        }
        if (!part.renameTo(done)) throw new IOException("can't save the keys");
        checked = false;
        readAt = -1;
        Prefs.version++;
        Backup.changed(Prefs.context());
    }
}
