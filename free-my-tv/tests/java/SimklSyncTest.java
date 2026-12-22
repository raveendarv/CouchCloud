package io.freemytv;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Run by tools/test.sh: whole runs of the sync against a fake Simkl that keeps a library. */
public final class SimklSyncTest {
    private static final long HALF_HOUR = SimklSync.LOOK_MS;
    private static int failures;

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    /** One person's library: series by TMDB id (Simkl id = 1000 + it), each a set of season × 10000 + episode; films. */
    static final class Library implements SimklTest.Reply {
        final Map<Integer, TreeSet<Integer>> shows = new TreeMap<>();
        final Map<Integer, Integer> changed = new TreeMap<>();
        final Set<Integer> films = new TreeSet<>();
        int stamp = 1, removedAt = 1, account = 12345;
        volatile Object[] trouble;   // the answer to everything
        String troubleOn = "";
        List<String> posts = new ArrayList<>();

        void watch(int show, int code) { shows.computeIfAbsent(show, k -> new TreeSet<>()).add(code); changed.put(show, ++stamp); }

        void unwatch(int show, int code) { shows.get(show).remove(code); changed.put(show, ++stamp); }

        void drop(int show) { shows.remove(show); changed.remove(show); removedAt = ++stamp; }

        String time(int stamp) { return String.format("\"2026-12-01T%02d:%02d:00Z\"", stamp / 60, stamp % 60); }

        @Override public synchronized Object[] to(String line, String body, String bearer) {
            if (trouble != null && line.contains(troubleOn)) return trouble;
            if (line.startsWith("GET /users/settings")) return new Object[] {200, "{\"account\":{\"id\":" + account + "}}"};
            if (line.startsWith("GET /sync/activities")) {
                String block = "{\"all\":" + time(stamp) + ",\"watching\":" + time(stamp) + ",\"removed_from_list\":" + time(removedAt) + "}";
                return new Object[] {200, "{\"all\":" + time(stamp) + ",\"tv_shows\":" + block + ",\"movies\":{\"completed\":" + films.size() + "}}", "X-RateLimit-Remaining", "400"};
            }
            if (line.contains("simkl_ids_only")) {
                List<String> l = new ArrayList<>();
                for (int s : shows.keySet()) l.add("{\"show\":{\"ids\":{\"simkl\":" + (1000 + s) + "}}}");
                return new Object[] {200, "{\"shows\":[" + String.join(",", l) + "]}"};
            }
            if (line.startsWith("GET /sync/all-items")) {
                eq(true, line.contains("extended=full,full_seasons_tmdb&episode_watched_at=yes&include_all_episodes="), "asks for the episodes");
                int since = 0;
                int at = line.indexOf("date_from=2026-12-01T");
                if (at > 0) since = Integer.parseInt(line.substring(at + 21, at + 23)) * 60 + Integer.parseInt(line.substring(at + 26, at + 28));
                List<String> l = new ArrayList<>(), m = new ArrayList<>();
                if (!line.contains("/movies") && !line.contains("/anime")) for (Map.Entry<Integer, TreeSet<Integer>> e : shows.entrySet()) {
                    if (changed.get(e.getKey()) <= since) continue;
                    List<String> eps = new ArrayList<>();
                    for (int c : e.getValue()) eps.add(c / 10000 + "." + c % 10000);
                    l.add(SimklStateTest.show(1000 + e.getKey(), e.getKey(), "watching", eps.size(), eps.toArray(new String[0])));
                }
                if (!line.contains("/shows") && !line.contains("/anime")) for (int f : films) m.add("{\"status\":\"completed\",\"movie\":{\"ids\":{\"simkl\":" + f + ",\"tmdb\":\"" + f + "\"}}}");
                List<String> parts = new ArrayList<>();
                if (!l.isEmpty()) parts.add("\"shows\":[" + String.join(",", l) + "]");
                if (!m.isEmpty()) parts.add("\"movies\":[" + String.join(",", m) + "]");
                return new Object[] {200, "{" + String.join(",", parts) + "}"};
            }
            posts.add(line.substring(5, line.indexOf('?')) + " " + body);
            boolean on = line.startsWith("POST /sync/history?");
            Map<?, ?> o = Simkl.map(Releases.json(body));
            if (!on) {   // a title without episodes would be deleted, with its rating
                eq("[shows]", o.keySet().toString(), "only episodes are taken back");
                for (Object t : (List<?>) o.get("shows")) {
                    List<?> seasons = (List<?>) Simkl.map(t).get("seasons");
                    eq(false, seasons.isEmpty(), "a season");
                    for (Object s : seasons) eq(false, ((List<?>) Simkl.map(s).get("episodes")).isEmpty(), "an episode");
                }
            }
            for (Object t : o.containsKey("shows") ? (List<?>) o.get("shows") : Collections.emptyList()) {
                int show = Integer.parseInt((String) Simkl.map(Simkl.map(t).get("ids")).get("tmdb"));
                for (Object s : (List<?>) Simkl.map(t).get("seasons")) for (Object e : (List<?>) Simkl.map(s).get("episodes")) {
                    int code = (int) (Simkl.number(Simkl.map(s), "number", 0) * 10000 + Simkl.number(Simkl.map(e), "number", 0));
                    if (on) watch(show, code);
                    else unwatch(show, code);
                }
            }
            for (Object t : o.containsKey("movies") ? (List<?>) o.get("movies") : Collections.emptyList()) {
                films.add(Integer.parseInt((String) Simkl.map(Simkl.map(t).get("ids")).get("tmdb")));
                stamp++;
            }
            return new Object[] {201, "{\"added\":{},\"not_found\":{\"movies\":[],\"shows\":[],\"episodes\":[]}}"};
        }
    }

    static final class Tv implements SimklSync.Local {
        final Set<Long> marks = new HashSet<>();
        boolean unreadable, full;

        @Override public Set<Long> watched() {
            return unreadable ? null : new HashSet<>(marks);
        }

        @Override public void apply(Set<Long> add, Set<Long> remove) throws IOException {
            if (full) throw new IOException("disk full");
            marks.addAll(add);
            marks.removeAll(remove);
        }
    }

    /** A TV signed in to a fake Simkl. */
    static final class World {
        final SimklTest.Clock clock = new SimklTest.Clock();
        final Library lib = new Library();
        final SimklTest.Fake fake = new SimklTest.Fake(lib);
        final File dir = SimklTest.dir();
        final Tv tv = new Tv();
        SimklSync sync = started();

        World() throws IOException {
            SimklTest.signIn(dir, "simkl_at_1", clock.now() + 6 * 86_400_000L);
        }

        SimklSync started() { return new SimklSync(SimklTest.simkl(dir, fake, clock), tv); }

        void mark(long m, boolean on) throws IOException {
            if (on) tv.marks.add(m);
            else tv.marks.remove(m);
            sync.changed(Collections.singleton(m), on);
            clock.now += SimklState.GATHER_MS;
        }

        int requests() { return fake.seen.size(); }
    }

    static long ep(int show, int season, int n) { return SimklState.episode(show, season, n); }

    public static void main(String[] args) throws Exception {
        bothWays();
        offlineAndRestarts();
        failedImports();
        limits();
        accounts();
        tooLarge();
        if (failures > 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("SimklSyncTest: all passed");
        System.exit(0);
    }

    static void bothWays() throws IOException {
        World w = new World();
        w.lib.watch(1, 10001);
        w.lib.watch(1, 10002);
        w.lib.films.add(603);
        w.tv.marks.add(ep(1, 1, 3));
        w.tv.marks.add(ep(2, 1, 1));
        eq(true, w.sync.due(), "connected: due");
        eq(true, w.sync.sync(false), "the import changed the TV");
        eq(new HashSet<>(Arrays.asList(ep(1, 1, 1), ep(1, 1, 2), ep(1, 1, 3), ep(2, 1, 1), SimklState.film(603))), w.tv.marks, "the TV has both");
        eq("{1=[10001, 10002, 10003], 2=[10001]}", w.lib.shows.toString(), "Simkl has both");
        eq(1, w.lib.posts.size(), "in one request");
        String order = "";
        for (String s : w.fake.seen) order += s.substring(s.indexOf('/'), s.indexOf('?')) + " ";
        eq("/users/settings /sync/activities /sync/all-items/shows /sync/all-items/movies /sync/all-items/anime /sync/history ", order, "activities before the lists");
        eq(false, w.sync.due(), "then nothing for a while");

        w.clock.now += HALF_HOUR;
        w.sync.sync(false);   // our own write comes back
        w.clock.now += HALF_HOUR;
        int n = w.requests();
        eq(true, w.sync.due(), "half an hour later");
        eq(false, w.sync.sync(false), "nothing changed");
        eq(n + 1, w.requests(), "one small request");

        w.lib.unwatch(1, 10002);
        w.lib.watch(1, 10004);
        w.lib.drop(2);
        w.clock.now += HALF_HOUR;
        eq(true, w.sync.sync(false), "changed on Simkl");
        eq(new HashSet<>(Arrays.asList(ep(1, 1, 1), ep(1, 1, 3), ep(1, 1, 4), SimklState.film(603))), w.tv.marks, "follows, the title taken off too");
        eq(true, w.fake.count("date_from=2026-12-01T") >= 2, "only what changed is asked for");

        w.lib.posts.clear();
        w.mark(ep(1, 1, 1), false);
        w.mark(ep(3, 2, 5), true);
        eq(true, w.sync.due(), "something to send");
        w.sync.sync(false);
        eq("{1=[10003, 10004], 3=[20005]}", w.lib.shows.toString(), "sent, and taken back");
        eq(2, w.lib.posts.size(), "one request each");
        w.clock.now += HALF_HOUR;
        w.sync.sync(false);
        w.clock.now += HALF_HOUR;
        w.sync.sync(false);
        eq(new HashSet<>(Arrays.asList(ep(1, 1, 3), ep(1, 1, 4), ep(3, 2, 5), SimklState.film(603))), w.tv.marks, "and stays that way");
        eq(2, w.lib.posts.size(), "nothing sent twice");
        // Films: one sent and taken back, one imported and taken back.
        w.mark(SimklState.film(700), true);
        w.sync.sync(false);
        w.mark(SimklState.film(700), false);
        w.mark(SimklState.film(603), false);
        eq(0, w.sync.status().waiting, "a film taken back doesn't wait");
        eq(false, w.sync.due(), "nor is anything due");
        for (int i = 0; i < 3; i++) {
            w.clock.now += HALF_HOUR + 60_000;
            w.sync.sync(false);
        }
        eq("[603, 700]", w.lib.films.toString(), "Simkl keeps both");
        eq(new HashSet<>(Arrays.asList(ep(1, 1, 3), ep(1, 1, 4), ep(3, 2, 5))), w.tv.marks, "the TV neither");
        eq(3, w.lib.posts.size(), "only the mark was sent");
        w.fake.server.stop(0);
    }

    static void offlineAndRestarts() throws IOException {
        World w = new World();
        w.lib.watch(1, 10001);
        w.sync.sync(false);
        w.lib.trouble = SimklTest.error(503, "x");
        w.mark(ep(1, 1, 2), true);
        w.sync.sync(false);
        eq(1, w.sync.status().waiting, "waits while Simkl is down");
        eq(SimklSync.FAILED, w.sync.status().error, "and says so");
        int n = w.requests();
        eq(false, w.sync.due(), "not at once");
        w.sync.sync(true);
        eq(n, w.requests(), "nor by hand");
        w.lib.trouble = null;
        w.sync = w.started();
        w.clock.now += 61_000;
        eq(true, w.sync.due(), "after a restart, a minute later");
        w.sync.sync(false);
        eq("[10001, 10002]", w.lib.shows.get(1).toString(), "there");
        eq(0, w.sync.status().waiting, "nothing waits");
        eq("", w.sync.status().error, "all well");

        // The answer got lost after Simkl had taken it: sent again, no harm.
        w.lib.trouble = new Object[] {200, "<html>"};
        w.lib.troubleOn = "/sync/history";
        w.mark(ep(1, 1, 3), true);
        w.sync.sync(false);
        eq(1, w.sync.status().waiting, "an answer that isn't one: waits");
        w.lib.trouble = null;
        w.clock.now += HALF_HOUR * 3;
        w.sync.sync(false);
        eq("[10001, 10002, 10003]", w.lib.shows.get(1).toString(), "sent again");

        // Marked while the lists were on their way.
        w.clock.now += HALF_HOUR;
        w.tv.unreadable = true;
        w.lib.watch(1, 10009);
        w.sync.sync(false);
        eq(3, w.tv.marks.size(), "the TV's marks can't be read: nothing done");
        w.tv.unreadable = false;
        w.tv.full = true;
        w.clock.now += HALF_HOUR * 3;
        w.sync.sync(false);
        w.tv.full = false;
        w.clock.now += HALF_HOUR * 3;
        w.sync.sync(false);
        eq(true, w.tv.marks.contains(ep(1, 1, 9)), "couldn't be saved: comes again");
        eq("[10001, 10002, 10003, 10009]", w.lib.shows.get(1).toString(), "and Simkl lost nothing");
        w.fake.server.stop(0);
        w.clock.now += HALF_HOUR * 3;
        w.sync.sync(false);
        eq(SimklSync.OFFLINE, w.sync.status().error, "no line");
        eq(4, w.tv.marks.size(), "nothing lost");
    }

    static void failedImports() throws IOException {
        for (Object[] bad : new Object[][] {SimklTest.error(500, "x"), {200, "{\"shows\":[{\"status\":"}, {200, ""}, {200, "<html>"}}) {
            World w = new World();
            w.tv.marks.add(ep(1, 1, 1));
            w.lib.trouble = bad;
            w.lib.troubleOn = "/sync/all-items/movies";
            eq(false, w.sync.sync(false), "half an import changes nothing");
            eq(Collections.singleton(ep(1, 1, 1)), w.tv.marks, "the TV keeps its marks");
            eq(0, w.lib.posts.size(), "and sends nothing");
            w.lib.trouble = null;
            w.clock.now += 6 * 60_000L + 1;
            w.sync.sync(false);
            eq("{1=[10001]}", w.lib.shows.toString(), "the next one works");
            w.fake.server.stop(0);
        }
        // An empty answer later on.
        World w = new World();
        w.lib.watch(1, 10001);
        w.lib.watch(2, 10001);
        w.sync.sync(false);
        for (String empty : new String[] {"{}", "null", "[]", ""}) {
            w.lib.drop(9);
            w.lib.stamp++;
            w.lib.trouble = new Object[] {200, empty};
            w.lib.troubleOn = "/sync/all-items";
            w.clock.now += 3 * HALF_HOUR;
            w.sync.sync(false);
            eq(2, w.tv.marks.size(), "an empty answer isn't \"nothing watched\": " + empty);
        }
        w.lib.troubleOn = "/sync/activities";
        w.clock.now += 3 * HALF_HOUR;
        w.sync.sync(false);
        eq(2, w.tv.marks.size(), "nor an empty /sync/activities");
        w.fake.server.stop(0);
    }

    static void limits() throws IOException {
        World w = new World();
        w.sync.sync(false);
        w.lib.trouble = new Object[] {429, "{\"error\":\"user_limit_exceeded\"}", "Retry-After", "7200", "X-RateLimit-Remaining", "0"};
        w.clock.now += HALF_HOUR;
        w.sync.sync(false);
        int n = w.requests();
        w.lib.trouble = null;
        w.clock.now += 7_000_000;
        eq(false, w.sync.due(), "the day's allowance is spent: waits as long as Simkl says");
        w.sync.sync(true);
        eq(n, w.requests(), "by hand too");
        w.clock.now += 300_000;
        eq(true, w.sync.due(), "then goes on");

        // Our own share of the day.
        w = new World();
        w.clock.now = SimklSync.midnight(w.clock.now()) + 1000;
        w.sync.sync(false);
        for (int i = 0; i < 200; i++) {
            w.clock.now += 60_000;
            w.sync.sync(true);
        }
        eq(SimklSync.DAILY, w.requests(), "never more than our share");
        eq(SimklSync.LIMIT, w.sync.status().error, "says so");
        w.clock.now = SimklSync.midnight(w.clock.now());
        eq(true, w.sync.due(), "a new day in New York");
        eq(1_772_341_200_000L, SimklSync.midnight(1_772_341_200_000L - 1), "midnight there, in winter: 05:00 UTC");
        eq(1_782_878_400_000L, SimklSync.midnight(1_782_878_400_000L - 1), "in summer: 04:00 UTC");

        // Two requests a second would block the app.
        w = new World();
        for (int i = 1; i <= 120; i++) w.tv.marks.add(ep(i, 1, 1));
        long before = w.clock.now();
        w.sync.sync(false);
        eq(3, w.lib.posts.size(), "120 series: 3 requests");
        eq(true, w.clock.now() - before >= 2 * Simkl.POST_GAP, "spaced");

        // The account's write lock.
        w.lib.trouble = SimklTest.error(400, "RATE_LIMIT");
        w.lib.troubleOn = "/sync/history";
        w.mark(ep(500, 1, 1), true);
        n = w.requests();
        w.sync.sync(false);
        eq(n + 2, w.requests(), "one more try, then later");
        eq(1, w.sync.status().waiting, "nothing given up");

        // Signed out: no loop, and what you mark goes with the next sign-in.
        w.lib.trouble = SimklTest.error(400, "invalid_grant");
        w.lib.troubleOn = "";
        Object[] no = {401, "{\"error\":\"invalid_token\"}"};
        Library lib = w.lib;
        w.fake.reply = (line, body, bearer) -> line.contains("/oauth2/") ? SimklTest.error(400, "invalid_grant") : bearer.endsWith("_1") ? no : lib.to(line, body, bearer);
        w.lib.trouble = null;
        w.clock.now += HALF_HOUR * 3;
        w.sync.sync(false);
        eq(Simkl.State.SIGN_IN_AGAIN, w.sync.status().state, "sign in again");
        n = w.requests();
        w.mark(ep(501, 1, 1), true);
        eq(false, w.sync.due(), "nothing due");
        w.sync.sync(true);
        eq(n, w.requests(), "nothing asked");
        again(w, "simkl_at_2", "g2");
        w.sync.sync(false);
        eq(true, w.lib.shows.containsKey(500) && w.lib.shows.containsKey(501), "sent after signing in again");
        eq(1, w.fake.count("/sync/all-items/shows"), "without another import: the same account");
        w.fake.server.stop(0);
    }

    private static void again(World w, String access, String grant) throws IOException {
        Simkl.write(new File(w.dir, Simkl.TOKEN_FILE), "{\"access\":\"" + access + "\",\"refresh\":\"r\",\"scope\":\"\",\"grant\":\"" + grant + "\",\"expires\":"
                + (w.clock.now() + 6 * 86_400_000L) + ",\"since\":" + w.clock.now() + "}");
    }

    static void accounts() throws IOException {
        World w = new World();
        w.lib.watch(1, 10001);
        w.sync.sync(false);
        // Someone else's account: an import again, so the first one's titles aren't "taken off".
        w.lib.shows.clear();
        w.lib.watch(2, 10001);
        w.lib.removedAt = ++w.lib.stamp;
        w.lib.account = 777;
        again(w, "simkl_at_1", "g2");
        w.sync.sync(false);
        eq(new HashSet<>(Arrays.asList(ep(1, 1, 1), ep(2, 1, 1))), w.tv.marks, "another account only adds");
        SimklSync.disconnect(SimklTest.simkl(w.dir, w.fake, w.clock));
        eq(false, new File(w.dir, SimklSync.FILE).exists(), "disconnected: the library is forgotten");
        eq(2, w.tv.marks.size(), "the marks stay");
        eq(false, w.sync.due(), "and nothing is due");
        w.sync.sync(true);
        w.sync.changed(Collections.singleton(ep(1, 1, 1)), true);
        eq(0, w.sync.status().waiting, "nothing is kept to send");
        w.fake.server.stop(0);
    }

    static void tooLarge() throws IOException {
        World w = new World();
        w.lib.watch(1, 10001);
        Library lib = w.lib;
        w.fake.reply = (line, body, bearer) -> {
            if (line.contains("/all-items/shows?") || (line.contains("/shows/completed") && line.contains("episodes=yes"))) return SimklTest.error(400, "max_items");
            if (line.contains("/shows/") && !line.contains("/shows/completed")) return new Object[] {200, "{}"};
            return lib.to(line, body, bearer);
        };
        w.sync.sync(false);
        eq(Collections.singleton(ep(1, 1, 1)), w.tv.marks, "a library too large for one answer comes in parts");
        eq(1, w.fake.count("/shows/completed?extended=full,full_seasons_tmdb&episode_watched_at=yes&include_all_episodes=original"), "the largest part lighter");
        w.fake.server.stop(0);
    }
}
