package io.freemytv;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Kids mode: every title that comes from TMDB passes through get() below, which takes out what isn't rated up to the
 * profile's age, and what is shown is looked up here once more (may). A title is asked its rating once and kept in
 * files/people/<id>/recs/ratings.txt. Not known, not rated, not answered: hidden. The rules are in Ages. This filters the
 * home screen; it is no lock on the TV.
 */
final class Kids {
    private static final String FILE = "ratings.txt";
    private static final long DAY = 86_400_000L, KEEP = 90 * DAY, KEEP_UNKNOWN = 7 * DAY;
    /** Titles asked about in one list, the best known first; the rest of a longer one (somebody's 300 roles) stays out. */
    private static final int MAX_ASKED = 40, MAX_KEPT = 5000;

    private static final class Rated {
        final int age;
        final long at;

        Rated(int age, long at) {
            this.age = age;
            this.at = at;
        }

        boolean fresh(long now) { return now - at < (age == Ages.UNKNOWN ? KEEP_UNKNOWN : KEEP); }
    }

    private static final Map<String, Rated> ratings = new LinkedHashMap<>();   // guarded by itself; the oldest first
    private static String region;   // ratings' country; null: not read yet
    private static ExecutorService io;

    private Kids() {}

    static boolean on() { return People.me().kids; }

    static boolean mayOpen(String pkg) { return People.me().mayOpen(pkg); }

    /** Suitable, as far as is known now; no waiting. Always true in a grown-up's profile. */
    static boolean may(String key) {
        if (!on()) return true;
        synchronized (ratings) {
            load();
            Rated r = ratings.get(key);
            return r != null && Ages.suits(r.age, People.me().age);
        }
    }

    static boolean may(Recs.Pick p) { return !on() || may(Recs.key(p)); }

    /** Suitable; asks TMDB when it isn't known. Off the UI thread. */
    static boolean check(Recs recs, String key) throws IOException {
        if (!on()) return true;
        if (!known(key)) {
            ask(recs, key);
            save();
        }
        return may(key);
    }

    /** A TMDB call in a kids' profile: refused (404) when it is about a title that doesn't suit, its lists without those. */
    static JSONObject get(Recs recs, String path) throws IOException, JSONException {
        String title = Ages.title(path);
        if (title != null && !check(recs, title)) throw new Recs.HttpError(404);
        String narrow = Ages.discover(path, Prefs.region(), People.me().age);
        JSONObject o = recs.ask(narrow);
        if (!narrow.equals(path) && o.optInt("total_results", 1) == 0) o = recs.ask(path);   // TMDB doesn't know that rating by this name
        Set<String> unknown = new LinkedHashSet<>();
        collect(o, unknown);
        askAll(recs, unknown);
        strip(o);
        return o;
    }

    // MARK: - A TMDB answer's titles

    /** The key of a title in a list, or null (a person, a season, a picture). */
    private static String key(JSONObject o) {
        int id = o.optInt("id");
        if (id <= 0) return null;
        String type = o.optString("media_type");
        if (type.equals("movie") || type.equals("tv")) return type + ":" + id;
        if (!type.isEmpty()) return null;
        if (o.has("original_title")) return "movie:" + id;
        return o.has("original_name") && (o.has("first_air_date") || o.has("origin_country")) ? "tv:" + id : null;
    }

    private static void collect(Object node, Set<String> unknown) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (Iterator<String> it = o.keys(); it.hasNext(); ) collect(o.opt(it.next()), unknown);
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            List<JSONObject> titles = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                collect(o, unknown);
                if (key(o) != null && !o.optBoolean("adult")) titles.add(o);
            }
            if (titles.size() > MAX_ASKED) titles.sort((x, y) -> Integer.compare(y.optInt("vote_count"), x.optInt("vote_count")));
            for (JSONObject o : titles.subList(0, Math.min(MAX_ASKED, titles.size()))) if (!known(key(o))) unknown.add(key(o));
        }
    }

    private static void strip(Object node) throws JSONException {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (Iterator<String> it = o.keys(); it.hasNext(); ) strip(o.opt(it.next()));
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = a.length() - 1; i >= 0; i--) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String key = key(o);
                if (key != null && (o.optBoolean("adult") || !may(key))) a.remove(i);
                else strip(o);
            }
        }
    }

    // MARK: - Ratings

    private static boolean known(String key) {
        synchronized (ratings) {
            load();
            Rated r = ratings.get(key);
            return r != null && r.fresh(System.currentTimeMillis());
        }
    }

    private static void askAll(Recs recs, Set<String> keys) throws IOException {
        if (keys.isEmpty()) return;
        ExecutorService pool;
        synchronized (Kids.class) {
            if (io == null) io = Ui.background(6);   // its own threads: the callers' wait for these
            pool = io;
        }
        List<Future<?>> jobs = new ArrayList<>();
        for (String key : keys) jobs.add(pool.submit(() -> {
            ask(recs, key);
            return null;
        }));
        int failed = 0;
        for (Future<?> job : jobs) {
            try {
                job.get();
            } catch (Exception e) {   // hidden for now; asked again with the next list that has it
                failed++;
            }
        }
        save();
        if (failed * 2 > keys.size()) throw new IOException("TMDB didn't answer about the age ratings");   // the list is fetched again later, not kept with holes
    }

    private static void ask(Recs recs, String key) throws IOException {
        boolean movie = key.startsWith("movie:");
        String of = Prefs.region();
        List<String[]> found = new ArrayList<>();
        try {
            JSONArray a = recs.ask(movie ? "/movie/" + key.substring(6) + "/release_dates" : "/tv/" + key.substring(3) + "/content_ratings").optJSONArray("results");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject r = a.optJSONObject(i);
                if (r == null) continue;
                String country = r.optString("iso_3166_1");
                if (!movie) found.add(new String[] {country, r.optString("rating")});
                JSONArray dates = movie ? r.optJSONArray("release_dates") : null;
                for (int j = 0; dates != null && j < dates.length(); j++) {
                    JSONObject d = dates.optJSONObject(j);
                    if (d != null) found.add(new String[] {country, d.optString("certification")});
                }
            }
        } catch (Recs.HttpError e) {
            if (e.code != 404) throw e;   // no such title: unrated
        } catch (JSONException e) {
            throw new IOException(e.getMessage());
        }
        synchronized (ratings) {
            load();
            if (!of.equals(region)) return;   // the country changed meanwhile
            ratings.remove(key);   // to the end: the newest
            ratings.put(key, new Rated(Ages.of(of, found), System.currentTimeMillis()));
        }
    }

    private static File file() { return new File(ProfileStore.dir(Prefs.context()), FILE); }

    /** Under `ratings`. Another country: all over again. */
    private static void load() {
        String now = Prefs.region();
        if (now.equals(region)) return;
        boolean first = region == null;
        region = now;
        ratings.clear();
        if (!first) return;
        String[] lines = Watching.read(file()).split("\n");
        if (!lines[0].equals(now)) return;
        for (String line : lines) {
            String[] p = line.split("\t");
            if (p.length != 3) continue;
            try {
                ratings.put(p[0], new Rated(Integer.parseInt(p[1]), Long.parseLong(p[2])));
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private static void save() {
        synchronized (ratings) {
            for (Iterator<String> it = ratings.keySet().iterator(); ratings.size() > MAX_KEPT; ) {
                it.next();
                it.remove();
            }
            StringBuilder b = new StringBuilder(region).append('\n');
            for (Map.Entry<String, Rated> e : ratings.entrySet()) b.append(e.getKey()).append('\t').append(e.getValue().age).append('\t').append(e.getValue().at).append('\n');
            //noinspection ResultOfMethodCallIgnored
            file().getParentFile().mkdirs();
            Watching.write(file(), b.toString());
        }
    }

    // MARK: - Continue Watching

    static final int NO = 0, YES = 1, WAIT = 2;
    private static final Map<String, Integer> byImdb = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * May this card show? Only of an allowed app, and only a title known for sure: opened from our own cards, or named by
     * its number (Jellyfin's films, Stremio's library). WAIT: settle() finds out, in the background.
     */
    static int entry(Watching.Entry e) {
        if (!on()) return YES;
        if (!mayOpen(e.pkg)) return NO;
        if (e.pickKind != null && e.pickId > 0) {
            String key = e.pickKind + ":" + e.pickId;
            return known(key) ? may(key) ? YES : NO : WAIT;
        }
        String imdb = imdb(e);
        return imdb == null ? NO : byImdb.getOrDefault(imdb, WAIT);
    }

    private static String imdb(Watching.Entry e) {
        String id = e.stremio && e.mediaId != null ? e.mediaId.replaceAll(":.*", "") : "";
        return id.matches("tt[0-9]+") ? id : null;
    }

    static void settle(Recs recs, Watching.Entry e) throws IOException, JSONException {
        if (e.pickKind != null && e.pickId > 0) {
            ask(recs, e.pickKind + ":" + e.pickId);
            save();
            return;
        }
        String imdb = imdb(e);
        if (imdb == null) return;
        JSONObject found = recs.api("/find/" + imdb + "?external_source=imdb_id");   // what doesn't suit is out of it
        int n = 0;
        for (String list : Arrays.asList("movie_results", "tv_results")) if (found.optJSONArray(list) != null) n += found.optJSONArray(list).length();
        byImdb.put(imdb, n > 0 ? YES : NO);
    }
}
