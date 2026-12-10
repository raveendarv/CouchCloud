package io.freemytv;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Whether Stremio has something to play for a title: your add-ons (Stremio's account, the same key as Continue
 * Watching) that serve streams for its kind and id are asked, all at once; any stream (a torrent, a link, an
 * "open in another app" externalUrl) counts. A series is asked about S1E1. Kept in memory: a yes for a day, a no 6 h.
 */
final class StremioStreams {
    /** Yes, no, or can't tell (no key, the account or every add-on failing): Stremio shows then, as before. */
    static final int YES = 1, NO = 0, UNKNOWN = -1;
    private static final long ADDONS_FOR = 6 * 3600_000L, YES_FOR = 24 * 3600_000L, NO_FOR = 6 * 3600_000L;
    private static final ExecutorService io = Ui.background(1), asks = Ui.background(6);
    private static final Map<String, long[]> answers = new HashMap<>();   // "movie/tt…" → {answer, at}; guarded by itself
    private static List<Object[]> addons;   // {base url, manifest}; guarded by the class; read only on `io`
    private static long addonsAt;

    private StremioStreams() {}

    /** The answer kept for this title, or null when it must be asked. */
    static Integer known(Recs.Pick p) {
        if (p.imdbId == null) return NO;   // Stremio's add-ons find titles by their IMDb id
        if (!Watching.hasStremioAccount()) return UNKNOWN;   // nothing to ask: shown at once, not popping in later
        synchronized (answers) {
            long[] a = answers.get(id(p));
            if (a == null) return null;
            long age = System.currentTimeMillis() - a[1];
            if (age < 0 || age > (a[0] == YES ? YES_FOR : NO_FOR)) return null;
            return (int) a[0];
        }
    }

    /** Asks in the background; `done` runs on that thread with the answer. */
    static void check(Recs.Pick p, java.util.function.IntConsumer done) {
        final String id = id(p), type = p.kind.equals("tv") ? "series" : "movie";
        final String videoId = p.kind.equals("tv") ? p.imdbId + ":1:1" : p.imdbId;
        io.execute(() -> {
            int answer = ask(type, videoId);
            AppLog.w("stremio streams " + id + ": " + (answer == YES ? "yes" : answer == NO ? "none" : "can't tell"));
            if (answer != UNKNOWN) synchronized (answers) { answers.put(id, new long[] {answer, System.currentTimeMillis()}); }
            done.accept(answer);
        });
    }

    private static String id(Recs.Pick p) {
        return p.kind + "/" + p.imdbId;
    }

    private static int ask(String type, String videoId) {
        List<Object[]> list;
        try {
            list = addons();
        } catch (Exception e) {
            AppLog.w("stremio add-ons: " + e.getMessage());
            return UNKNOWN;
        }
        List<Future<Integer>> pending = new ArrayList<>();
        for (Object[] a : list) {
            if (!serves((JSONObject) a[1], type, videoId)) continue;
            final String url = a[0] + "/stream/" + type + "/" + android.net.Uri.encode(videoId) + ".json";
            pending.add(asks.submit(() -> {
                JSONArray streams = new JSONObject(get(url)).optJSONArray("streams");
                return streams != null && streams.length() > 0 ? YES : NO;
            }));
        }
        boolean failed = false;
        for (Future<Integer> f : pending) {
            try {
                if (f.get(20, TimeUnit.SECONDS) == YES) return YES;
            } catch (Exception e) {
                failed = true;
            }
        }
        return failed ? UNKNOWN : NO;   // every add-on answered with an empty list (or none serves this kind)
    }

    /** The add-ons of your Stremio account, from Stremio's API (what the app on the TV has installed). */
    private static synchronized List<Object[]> addons() throws IOException, JSONException {
        long now = System.currentTimeMillis();
        if (addons != null && now - addonsAt < ADDONS_FOR && now >= addonsAt) return addons;
        String key = Config.STREMIO_AUTH_KEY.trim();
        if (key.isEmpty()) throw new IOException("no Stremio key (tools/stremio_login.py)");
        JSONObject reply = Watching.postJson("https://api.strem.io/api/addonCollectionGet",
                new JSONObject().put("type", "AddonCollectionGet").put("authKey", key).put("update", true));
        if (reply.has("error")) throw new IOException(reply.getJSONObject("error").optString("message", "Stremio refused") + " (sign in again with tools/stremio_login.py)");
        JSONArray a = reply.getJSONObject("result").getJSONArray("addons");
        List<Object[]> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            String url = o.optString("transportUrl", "");
            JSONObject manifest = o.optJSONObject("manifest");
            if (!url.startsWith("http") || manifest == null) continue;
            // Local Files: Stremio's own server on the TV, up only while Stremio runs, and never a stream for a title from here.
            if (url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")) continue;
            out.add(new Object[] {url.replaceFirst("/manifest\\.json$", ""), manifest});
        }
        addons = out;
        addonsAt = now;
        return out;
    }

    /** The add-on's manifest offers streams for this type and id (a resource's own types and prefixes win over the manifest's). */
    static boolean serves(JSONObject manifest, String type, String id) {
        JSONArray resources = manifest.optJSONArray("resources");
        for (int i = 0; resources != null && i < resources.length(); i++) {
            Object r = resources.opt(i);
            JSONArray types = manifest.optJSONArray("types"), prefixes = manifest.optJSONArray("idPrefixes");
            if (r instanceof JSONObject) {
                JSONObject o = (JSONObject) r;
                if (!"stream".equals(o.optString("name"))) continue;
                if (o.has("types")) types = o.optJSONArray("types");
                if (o.has("idPrefixes")) prefixes = o.optJSONArray("idPrefixes");
            } else if (!"stream".equals(r)) {
                continue;
            }
            if (!has(types, type)) continue;
            if (prefixes == null) return true;
            for (int j = 0; j < prefixes.length(); j++) if (id.startsWith(prefixes.optString(j))) return true;
        }
        return false;
    }

    private static boolean has(JSONArray a, String s) {
        for (int i = 0; a != null && i < a.length(); i++) if (s.equals(a.optString(i))) return true;
        return false;
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        try {
            int code = c.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[16384];
                int n;
                while ((n = in.read(chunk)) > 0) buffer.write(chunk, 0, n);
                return buffer.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }
}
