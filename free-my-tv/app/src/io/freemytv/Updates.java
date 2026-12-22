package io.freemytv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Says when there is a newer Free My TV: once a day (Home Settings turns it on or off) it asks GitHub for the latest
 * release and remembers its version. The settings show it with a QR code to the release page, the bell once per
 * version. Nothing is downloaded or installed. Kept in home-ui, which only :home writes.
 */
final class Updates {
    private static final String LATEST = "https://api.github.com/repos/raveendarv/CouchCloud/releases/latest";
    /** Fixed, never from the answer: what the QR code opens. */
    static final String PAGE = "https://github.com/raveendarv/CouchCloud/releases/latest";
    private static final long EVERY = 24 * 3600_000L, OFFLINE_WAIT = 30 * 60_000L;
    private static volatile long failedAt = -OFFLINE_WAIT;   // GitHub wasn't reached (elapsedRealtime)

    private Updates() {}

    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("home-ui", Context.MODE_PRIVATE);
    }

    private static volatile String installed;

    static String installed(Context c) {
        if (installed != null) return installed;
        try {
            return installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** The newer version there is ("1.2"), "" without one (or with the notices off). */
    static String available(Context c) {
        String latest = Prefs.updates() ? store(c).getString("updateLatest", "") : "";
        return Version.newer(latest, installed(c)) ? Version.plain(latest) : "";
    }

    /** A day has passed since GitHub was asked (half an hour, when it wasn't reached). */
    private static boolean due(Context c) {
        long now = System.currentTimeMillis(), at = store(c).getLong("updateAskedAt", 0);
        return Prefs.updates() && !(now >= at && now - at < EVERY) && android.os.SystemClock.elapsedRealtime() - failedAt >= OFFLINE_WAIT;
    }

    /** From the screens' ticks: asks GitHub when it is time, on a thread of its own. Quiet when there is no release or no network. */
    static void check(Context c) {
        if (due(c)) new Thread(() -> ask(c), "updates").start();
    }

    private static synchronized void ask(Context c) {
        if (!due(c)) return;
        long now = System.currentTimeMillis();
        try {
            String tag = latest();
            SharedPreferences.Editor e = store(c).edit().putLong("updateAskedAt", now);
            if (tag != null) e.putString("updateLatest", tag);
            e.apply();
        } catch (IOException | JSONException | RuntimeException e) {
            failedAt = android.os.SystemClock.elapsedRealtime();
            AppLog.w("updates: " + e.getClass().getSimpleName());
        }
    }

    /** The latest release's tag; "" without a release yet (404), null when GitHub won't say (too many asked from this address). */
    private static String latest() throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(LATEST).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "FreeMyTV");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            if (c.getResponseCode() != 200) return c.getResponseCode() == 404 ? "" : null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) > 0 && out.size() < 1 << 20; ) out.write(b, 0, n);
                return new JSONObject(out.toString("UTF-8")).optString("tag_name");
            }
        } finally {
            c.disconnect();
        }
    }

    /** The version to put in the bell now, "" when it was told already. Each is told once. */
    static String untold(Context c) {
        String v = available(c);
        if (v.isEmpty() || v.equals(store(c).getString("updateTold", ""))) return "";
        store(c).edit().putString("updateTold", v).apply();
        return v;
    }
}
