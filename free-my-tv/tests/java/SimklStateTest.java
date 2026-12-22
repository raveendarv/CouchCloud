package io.freemytv;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Run by tools/test.sh: the rules that merge the TV's marks and Simkl's. */
public final class SimklStateTest {
    private static final long NOW = 1_800_000_000_000L, LATER = NOW + 3600_000L;
    private static int failures;

    static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    static Set<Long> set(Long... marks) { return new HashSet<>(Arrays.asList(marks)); }

    static long ep(int show, int season, int n) { return SimklState.episode(show, season, n); }

    static List<SimklState.Row> rows(String json) throws IOException {
        List<SimklState.Row> out = new ArrayList<>();
        SimklState.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), (type, o) -> {
            SimklState.Row r = SimklState.row(type, o);
            if (r != null) out.add(r);
        });
        return out;
    }

    /** A series: `eps` are "season.number" (TMDB's the same); a "!" after one: no TMDB number; "-": listed, not watched. */
    static String show(int simkl, int tmdb, String status, int count, String... eps) {
        StringBuilder b = new StringBuilder("{\"status\":\"" + status + "\",\"watched_episodes_count\":" + count
                + ",\"show\":{\"title\":\"A \\\"{[\",\"ids\":{\"simkl\":" + simkl + ",\"tmdb\":\"" + tmdb + "\"},\"ext_ids\":null},\"seasons\":[");
        for (int i = 0; i < eps.length; i++) {
            String[] n = eps[i].replaceAll("[!-]", "").split("\\.");
            b.append(i > 0 ? "," : "").append("{\"number\":" + n[0] + ",\"episodes\":[{\"number\":" + n[1]
                    + ",\"watched_at\":" + (eps[i].endsWith("-") ? "null" : "\"2026-05-15T00:32:20Z\"")
                    + (eps[i].endsWith("!") ? "" : ",\"tmdb\":{\"season\":" + n[0] + ",\"episode\":" + n[1] + "}") + "}]}");
        }
        return b.append("]}").toString();
    }

    static String shows(String... s) { return "{\"shows\":[" + String.join(",", s) + "]}"; }

    static String movie(int simkl, int tmdb, String status) {
        return "{\"movies\":[{\"status\":\"" + status + "\",\"movie\":{\"ids\":{\"simkl\":" + simkl + ",\"tmdb\":" + tmdb + "}}}]}";
    }

    private static SimklState.Plan merge(SimklState s, String json, Set<Long> local, long now) throws IOException {
        SimklState.Plan p = s.merge(rows(json), Collections.<String>emptySet(), local, now);
        local.addAll(p.add);
        local.removeAll(p.remove);
        return p;
    }

    public static void main(String[] args) throws Exception {
        firstImportOnlyAdds();
        importOfNothing();
        removals();
        whatDoesNotRemove();
        yourLastWordWins();
        titlesTakenOff();
        films();
        filmsTakenBack();
        anime();
        requests();
        unknownAndRefused();
        reading();
        onDisk();
        if (failures > 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("SimklStateTest: all passed");
    }

    static void firstImportOnlyAdds() throws IOException {
        SimklState s = new SimklState();
        Set<Long> local = set(ep(1, 1, 1), ep(1, 1, 2), ep(9, 1, 1), SimklState.film(5));
        SimklState.Plan p = merge(s, shows(show(100, 1, "watching", 2, "1.2", "1.3", "1.4-")), local, NOW);
        eq(set(ep(1, 1, 3)), p.add, "import: what only Simkl has comes");
        eq(set(), p.remove, "import: nothing goes");
        eq(set(ep(1, 1, 1), ep(9, 1, 1), SimklState.film(5)), s.ops.keySet(), "import: what only the TV has is sent, no more");
        eq(true, s.next(NOW).body.contains(SimklState.LONG_AGO), "old marks don't claim to be watched today");
        merge(s, "{}", local, LATER);
        eq(3, s.ops.size(), "the same marks aren't queued twice");

        // All watched there, numbered another way: not a flood of episodes Simkl has already.
        s = new SimklState();
        local = set(ep(1, 1, 1), ep(1, 1, 30), ep(1, 1, 31));
        merge(s, shows(show(100, 1, "completed", 3, "1.1", "2.1!", "2.2!")), local, NOW);
        eq(set(), s.ops.keySet(), "a finished series isn't sent again");
        eq(3, local.size(), "and stays marked here");
    }

    static void importOfNothing() throws IOException {
        for (String empty : new String[] {"{}", "null", "[]", "{\"shows\":[],\"movies\":[]}"}) {
            SimklState s = new SimklState();
            Set<Long> local = set(ep(1, 1, 1));
            SimklState.Plan p = merge(s, empty, local, NOW);
            eq(set(), p.remove, "an empty library removes nothing: " + empty);
            eq(1, s.ops.size(), "it gets ours: " + empty);
        }
    }

    static void removals() throws IOException {
        SimklState s = new SimklState();
        Set<Long> local = set();
        merge(s, shows(show(100, 1, "watching", 3, "1.1", "1.2", "1.3")), local, NOW);
        eq(3, local.size(), "imported");
        SimklState.Plan p = merge(s, shows(show(100, 1, "watching", 2, "1.1", "1.3")), local, LATER);
        eq(set(ep(1, 1, 2)), p.remove, "unwatched on Simkl: unwatched here");
        eq(set(), s.ops.keySet(), "and not sent back");
        merge(s, "{}", local, LATER);
        eq(set(), s.ops.keySet(), "nor at the next look");
        p = merge(s, shows(show(100, 1, "plantowatch", 0)), local, LATER);
        eq(2, p.remove.size(), "a count of 0 and no episodes: all unwatched");
        p = merge(s, shows(show(100, 1, "watching", 1, "1.2")), local, LATER);
        eq(set(ep(1, 1, 2)), p.add, "watched there again: here too");

        // A mark only the TV ever had isn't Simkl's to remove.
        s = new SimklState();
        local = set(ep(1, 1, 9));
        merge(s, shows(show(100, 1, "watching", 1, "1.1")), local, NOW);
        p = merge(s, shows(show(100, 1, "watching", 1, "1.1")), local, LATER);
        eq(set(), p.remove, "never on Simkl: stays");
    }

    static void whatDoesNotRemove() throws IOException {
        String full = shows(show(100, 1, "watching", 3, "1.1", "1.2", "1.3"));
        String[][] cases = {
                {"no change listed", "{}"},
                {"fewer episodes than it counts", shows(show(100, 1, "completed", 3, "1.1"))},
                {"no episodes although it counts some", shows(show(100, 1, "completed", 3))},
                {"no count", "{\"shows\":[{\"status\":\"watching\",\"show\":{\"ids\":{\"simkl\":100,\"tmdb\":\"1\"}}}]}"},
                {"only ids", "{\"shows\":[{\"show\":{\"ids\":{\"simkl\":100}}}]}"},
                {"its TMDB number got lost", shows(show(100, 1, "watching", 3, "1.1", "1.2", "1.3!"))},
                {"another TMDB series now", shows(show(100, 77, "watching", 1, "1.1"))},
        };
        for (String[] c : cases) {
            SimklState s = new SimklState();
            Set<Long> local = set();
            merge(s, full, local, NOW);
            SimklState.Plan p = merge(s, c[1], local, LATER);
            eq(set(), p.remove, "removes nothing: " + c[0]);
            // The next whole answer still finds the real removal.
            p = merge(s, shows(show(100, 1, "watching", 2, "1.1", "1.2")), local, LATER);
            if (!c[0].startsWith("another")) eq(set(ep(1, 1, 3)), p.remove, "but later does: " + c[0]);
        }
    }

    static void yourLastWordWins() throws IOException {
        String has = shows(show(100, 1, "watching", 1, "1.1")), hasNot = shows(show(100, 1, "watching", 0));
        long m = ep(1, 1, 1);
        // Taken back here, still waiting: an answer that has it doesn't bring it back.
        SimklState s = new SimklState();
        Set<Long> local = set();
        merge(s, has, local, NOW);
        local.remove(m);
        s.mark(m, false, NOW);
        eq(set(), merge(s, has, local, NOW + 1).add, "waiting: a stale answer doesn't mark it again");
        // Sent; an answer from before it landed.
        SimklState.Batch b = s.next(NOW + SimklState.GATHER_MS);
        eq(false, b.on, "a removal");
        s.sending(b);
        s.sent(b, null, NOW + 30_000);
        eq(set(), merge(s, has, local, NOW + 31_000).add, "just landed: a stale answer doesn't mark it again");
        eq(set(), s.ops.keySet(), "nothing left to send");
        eq(set(m), merge(s, has, local, NOW + 30_000 + SimklState.LANDED_MS + 1).add, "marked on Simkl later on: comes");

        // Marked here, still waiting: an answer without it doesn't unmark it.
        s = new SimklState();
        local = set();
        merge(s, has, local, NOW);
        s.mark(m, true, NOW);
        eq(set(), merge(s, hasNot, local, NOW + 1).remove, "waiting: a stale answer doesn't unmark it");

        // Taken back during the import, before Simkl was ever known to have it.
        s = new SimklState();
        local = set();
        s.mark(m, false, NOW);
        eq(set(), merge(s, has, local, NOW).add, "taken back during the import");
        eq(false, s.next(NOW + SimklState.GATHER_MS).on, "and Simkl is told");

        // Marked and taken back before anything went: nothing to say.
        s = new SimklState();
        s.mark(m, true, NOW);
        s.mark(m, false, NOW + 1);
        eq(0, s.ops.size(), "marked and taken back: nothing goes");

        // Taken back while the mark is on its way: the answer to the first doesn't finish the second.
        s = new SimklState();
        s.mark(m, true, NOW);
        b = s.next(LATER);
        s.sending(b);
        s.mark(m, false, LATER);
        s.sent(b, null, LATER + 1);
        eq(false, s.ops.get(m).on, "changed on the way: the removal still goes");
    }

    static void titlesTakenOff() throws IOException {
        SimklState s = new SimklState();
        Set<Long> local = set();
        merge(s, shows(show(100, 1, "watching", 1, "1.1"), show(200, 2, "watching", 1, "1.1"), show(300, 3, "watching", 1, "1.1")), local, NOW);
        Set<String> moved = new HashSet<>(Collections.singletonList("shows"));
        Map<String, Set<Integer>> ids = new HashMap<>();
        eq(set(), s.gone(ids, moved), "an empty list isn't believed");
        ids.put("movies", new HashSet<>(Arrays.asList(7)));
        eq(set(), s.gone(ids, moved), "nor one without the series");
        ids.put("shows", new HashSet<>(Arrays.asList(100)));
        ids.put("anime", new HashSet<>(Arrays.asList(200)));
        eq(set(), s.gone(ids, Collections.<String>emptySet()), "nothing was taken off");
        Set<String> gone = s.gone(ids, moved);
        eq("[shows/300]", gone.toString(), "gone, not the one that is an anime now");
        SimklState.Plan p = s.merge(new ArrayList<>(), gone, local, LATER);
        eq(set(ep(3, 1, 1)), p.remove, "its episodes go");
    }

    static void films() throws IOException {
        SimklState s = new SimklState();
        long f = SimklState.film(603);
        Set<Long> local = set();
        eq(set(), merge(s, movie(5, 603, "plantowatch"), local, NOW).add, "planned isn't watched");
        eq(set(f), merge(s, movie(5, 603, "completed"), local, NOW).add, "watched there");
        eq(set(), merge(s, movie(5, 604, "completed"), local, NOW).remove, "another TMDB id, still watched");
        // The TV can keep it (rated on TMDB): it isn't sent back and forth.
        SimklState.Plan p = s.merge(rows(movie(5, 603, "plantowatch")), Collections.<String>emptySet(), local, LATER);
        eq(true, p.remove.contains(f), "not watched any more");
        merge(s, "{}", set(f), LATER);
        eq(set(), s.ops.keySet(), "kept here: not sent again");
        s.mark(f, true, LATER);
        eq(1, s.ops.size(), "unless you mark it again");
    }

    /** Taking a film back on the TV: Simkl keeps it, and it doesn't come back. */
    static void filmsTakenBack() throws IOException {
        long f = SimklState.film(603);
        String has = movie(5, 603, "completed");
        // After an import.
        SimklState s = new SimklState();
        Set<Long> local = set();
        merge(s, has, local, NOW);
        local.remove(f);
        s.mark(f, false, NOW);
        quiet(s, "after an import");
        for (int i = 1; i < 5; i++) eq(set(), merge(s, has, local, NOW + i * LATER).add, "after an import: stays off");
        s.mark(f, true, LATER);
        local.add(f);
        eq(true, s.next(2 * LATER).on, "marked again: sent");
        local.remove(f);
        s.ops.clear();
        merge(s, movie(5, 603, "plantowatch"), local, LATER);
        eq(set(f), merge(s, has, local, LATER).add, "taken off and watched again on Simkl: comes");
        eq(set(f), merge(s, movie(5, 603, "plantowatch"), local, LATER).remove, "and goes when it goes there");

        // One we just sent, before any answer had it; the next look is half an hour later or more.
        for (long wait : new long[] {60_000, 31 * 60_000L, 5 * 86_400_000L}) {
            s = new SimklState();
            local = set(f);
            s.mark(f, true, NOW);
            SimklState.Batch b = s.next(NOW + SimklState.GATHER_MS);
            s.sending(b);
            s.sent(b, null, NOW + SimklState.GATHER_MS);
            local.remove(f);
            s.mark(f, false, NOW + SimklState.GATHER_MS + 1);
            quiet(s, "just sent");
            eq(set(), merge(s, "{}", local, NOW + wait).add, "not in the answer yet");
            s = SimklState.parse(s.text());
            eq(set(), merge(s, has, local, NOW + wait).add, "just sent: stays off after " + wait);
            eq(0, s.ops.size(), "the op has done its work");
            eq(set(), merge(s, has, local, NOW + 2 * wait).add, "and stays off");
        }

        // Before the first import; and one Simkl hasn't got.
        s = new SimklState();
        local = set();
        s.mark(f, false, NOW);
        s.mark(SimklState.film(9), false, NOW);
        quiet(s, "before the import");
        eq(set(), merge(s, has, local, NOW + 1).add, "before the import: stays off");
        eq(0, s.ops.size(), "nothing kept");
        eq(set(), merge(s, has, local, LATER).add, "nor later");
        eq(set(SimklState.film(9)), merge(s, movie(6, 9, "completed"), local, LATER).add, "watched on Simkl afterwards: comes");
    }

    private static void quiet(SimklState s, String what) {
        eq(null, s.next(NOW + 9 * 86_400_000L), what + ": nothing is sent");
        eq(false, s.due(NOW + 9 * 86_400_000L), what + ": nothing is due");
        eq(0, s.waiting(), what + ": nothing waits");
    }

    static void anime() throws IOException {
        // Two Simkl titles of one TMDB series, numbered in its seasons.
        String one = "{\"anime_type\":\"tv\",\"status\":\"completed\",\"watched_episodes_count\":1,\"show\":{\"ids\":{\"simkl\":39687,\"tmdb\":\"1429\"}},"
                + "\"seasons\":[{\"number\":1,\"episodes\":[{\"number\":1,\"watched_at\":\"2026-01-01T00:00:00Z\",\"tmdb\":{\"season\":1,\"episode\":1}}]}]}";
        String two = "{\"anime_type\":\"tv\",\"status\":\"watching\",\"watched_episodes_count\":2,\"show\":{\"ids\":{\"simkl\":931899,\"tmdb\":\"1429\"}},"
                + "\"seasons\":[{\"number\":1,\"episodes\":[{\"number\":1,\"watched_at\":\"2026-01-01T00:00:00Z\",\"tmdb\":{\"season\":3,\"episode\":13}},"
                + "{\"number\":2,\"watched_at\":\"2026-01-01T00:00:00Z\",\"tvdb\":{\"season\":3,\"episode\":14}}]}]}";
        SimklState s = new SimklState();
        Set<Long> local = set(ep(1429, 2, 1));
        SimklState.Plan p = merge(s, "{\"anime\":[" + one + "," + two + "]}", local, NOW);
        eq(set(ep(1429, 1, 1), ep(1429, 3, 13)), p.add, "TMDB's numbers; TVDB's alone aren't used");
        eq(set(ep(1429, 2, 1)), s.ops.keySet(), "one part finished doesn't finish the series");
        p = merge(s, "{\"anime\":[" + two.replace("\"watched_episodes_count\":2", "\"watched_episodes_count\":0").replace("\"2026-01-01T00:00:00Z\"", "null") + "]}", local, LATER);
        eq(set(ep(1429, 3, 13)), p.remove, "unwatched in one part: the other parts stay");

        // An anime film with a TMDB id that may be its series'.
        String film = "{\"anime\":[{\"anime_type\":\"movie\",\"status\":\"completed\",\"watched_episodes_count\":1,\"show\":{\"ids\":{\"simkl\":7,\"tmdb\":\"1429\"}},"
                + "\"seasons\":[{\"number\":1,\"episodes\":[{\"number\":1,\"watched_at\":\"2026-01-01T00:00:00Z\"}]}]}]}";
        long f = SimklState.film(1429);
        eq(set(), merge(new SimklState(), film, set(), NOW).add, "an anime film the TV doesn't know: left alone");
        s = new SimklState();
        local = set(f);
        merge(s, film, local, NOW);
        eq(set(), s.ops.keySet(), "one it knows: both have it");
        eq(set(f), merge(s, film.replace("completed", "plantowatch"), local, LATER).remove, "and it can be taken back");

        // Will & Grace: TMDB has the revival as a series of its own.
        String wg = "{\"shows\":[{\"status\":\"watching\",\"watched_episodes_count\":2,\"show\":{\"ids\":{\"simkl\":1357,\"tmdb\":\"4454\"},\"ext_ids\":{\"tmdb\":["
                + "{\"ext_id\":\"74321\",\"seasons\":[[9,11]],\"episodes\":null,\"ext_seasons\":[[1,3]],\"ext_episodes\":null},"
                + "{\"ext_id\":\"74321\",\"seasons\":[0],\"episodes\":[12],\"ext_seasons\":[0],\"ext_episodes\":[1]}]}},\"seasons\":["
                + "{\"number\":0,\"episodes\":[{\"number\":12,\"watched_at\":\"x\",\"tmdb\":{\"season\":0,\"episode\":1}},{\"number\":11,\"watched_at\":\"x\",\"tmdb\":{\"season\":0,\"episode\":9}}]},"
                + "{\"number\":8,\"episodes\":[{\"number\":1,\"watched_at\":\"x\",\"tmdb\":{\"season\":8,\"episode\":1}}]},"
                + "{\"number\":11,\"episodes\":[{\"number\":18,\"watched_at\":\"x\",\"tmdb\":{\"season\":3,\"episode\":18}}]}]}]}";
        eq(set(ep(74321, 0, 1), ep(4454, 0, 9), ep(4454, 8, 1), ep(74321, 3, 18)), merge(new SimklState(), wg, set(), NOW).add, "parts TMDB lists on their own");
    }

    static void requests() {
        SimklState s = new SimklState();
        s.mark(ep(1399, 1, 2), true, NOW);
        s.mark(ep(1399, 1, 1), true, NOW);
        s.mark(ep(1399, 0, 1), true, NOW);
        s.ops.get(ep(1399, 0, 1)).at = 0;
        s.mark(SimklState.film(603), true, NOW);
        eq(null, s.next(NOW), "gathers for a moment");
        eq(false, s.due(NOW), "not due yet");
        eq("{\"movies\":[{\"ids\":{\"tmdb\":\"603\"},\"watched_at\":\"2027-01-15T08:00:00Z\"}],\"shows\":[{\"ids\":{\"tmdb\":\"1399\"},\"use_tmdb_seasons\":true,\"seasons\":["
                + "{\"number\":0,\"episodes\":[{\"number\":1,\"watched_at\":\"1970-01-01T00:00:01Z\"}]},"
                + "{\"number\":1,\"episodes\":[{\"number\":2,\"watched_at\":\"2027-01-15T08:00:00Z\"},{\"number\":1,\"watched_at\":\"2027-01-15T08:00:00Z\"}]}]}]}",
                s.next(LATER).body, "one request for all");
        s = new SimklState();
        s.mark(ep(1399, 1, 2), false, NOW);
        eq("{\"shows\":[{\"ids\":{\"tmdb\":\"1399\"},\"use_tmdb_seasons\":true,\"seasons\":[{\"number\":1,\"episodes\":[{\"number\":2}]}]}]}",
                s.next(LATER).body, "an episode taken back names its episode, never the whole series");

        s = new SimklState();
        for (int show = 1; show <= 60; show++) for (int e = 1; e <= 20; e++) s.mark(ep(show, 1, e), true, NOW);
        int requests = 0, sent = 0;
        for (SimklState.Batch b; (b = s.next(LATER)) != null; requests++) {
            eq(true, b.titles <= SimklState.MAX_TITLES && b.ops.size() <= SimklState.MAX_EPISODES, "within the limits");
            sent += b.ops.size();
            s.sending(b);
            s.sent(b, null, LATER);
        }
        eq(1200, sent, "all sent once");
        eq(3, requests, "in few requests");
    }

    static void unknownAndRefused() {
        SimklState s = new SimklState();
        long e1 = ep(1, 1, 1), e2 = ep(1, 1, 2), other = ep(2, 1, 1), f = SimklState.film(9);
        for (long m : new long[] {e1, e2, other, f}) s.mark(m, true, NOW);
        SimklState.Batch b = s.next(LATER);
        s.sending(b);
        s.sent(b, Releases.json("{\"not_found\":{\"movies\":[{\"ids\":{\"tmdb\":\"9\"}}],\"shows\":[{\"ids\":{\"tmdb\":2},\"seasons\":[]}],"
                + "\"episodes\":[{\"ids\":{\"tmdb\":\"1\"},\"seasons\":[{\"number\":1,\"episodes\":[{\"number\":2}]}]}]}}"), LATER);
        eq(set(e2, other, f), s.ops.keySet(), "what Simkl doesn't know waits");
        eq(null, s.next(LATER + 3600_000), "for a day");
        long at = LATER;
        for (int i = 0; i < 10 && !s.ops.isEmpty(); i++) {
            at += SimklState.UNKNOWN_MS;
            b = s.next(at);
            s.sending(b);
            s.sent(b, Releases.json("{\"not_found\":{\"movies\":[{\"ids\":{\"tmdb\":\"9\"}}],\"shows\":[{\"ids\":{\"tmdb\":2}},{\"ids\":{\"tmdb\":1}}],\"episodes\":[]}}"), at);
        }
        eq(LATER + (SimklState.UNKNOWN_TRIES - 1) * SimklState.UNKNOWN_MS, at, "given up after some days");
        s.merge(new ArrayList<>(), Collections.<String>emptySet(), set(e1, e2, other, f), at);
        eq(0, s.ops.size(), "and not queued again by itself");

        // One title Simkl refuses doesn't hold up the others.
        s = new SimklState();
        for (int i = 1; i <= 8; i++) s.mark(ep(i, 1, 1), true, NOW);
        int tries = 0, sent = 0;
        for (; (b = s.next(LATER)) != null && tries < 50; tries++) {
            s.sending(b);
            if (b.body.contains("\"tmdb\":\"6\"")) {
                s.rejected(b);
            } else {
                sent += b.ops.size();
                s.sent(b, null, LATER);
            }
        }
        eq(7, sent, "the others went");
        eq(true, tries < 12, "in a few tries: " + tries);
    }

    static void reading() throws IOException {
        String whole = shows(show(100, 1, "watching", 1, "1.1"), show(200, 2, "watching", 1, "1.1"));
        eq(2, rows(whole).size(), "two titles, braces and quotes in a name");
        eq(2, rows(" \n" + whole.replace(",", " ,\n ").replace(":", " : ") + "\n").size(), "spaces");
        for (int cut = 1; cut < whole.length(); cut++) if (reads(whole.substring(0, cut))) eq("refused", cut, "cut short");
        for (String bad : new String[] {"", "<html>", "{\"error\":\"x\"}", "{\"error\":{}}", "{\"code\":1}", "nothing", "[1]", "{\"shows\":{}}", "{\"shows\":[{\"a\" 1}]}"}) {
            if (reads(bad)) eq("refused", bad, "not a library");
        }
        eq(0, rows("{\"shows\":[{\"is_rewatch\":true,\"show\":{\"ids\":{\"simkl\":1}}},{\"show\":{}},3,[]]}").size(), "rewatches and titles without an id");
    }

    private static boolean reads(String text) {
        try {
            rows(text);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static void onDisk() throws IOException {
        SimklState s = new SimklState();
        Set<Long> local = set(ep(5, 1, 1), SimklState.film(3), SimklState.film(2));
        merge(s, shows(show(100, 1, "watching", 5, "0.1", "1.1", "1.2", "1.3", "2.1", "2.5!")), local, NOW);
        s.mark(ep(1, 1, 2), false, NOW);
        s.snapshot = "{\"all\":\"2026-05-08T14:23:11Z\"}";
        s.account = "12345";
        s.ours.add(ep(7, 1, 1));
        s.settled.add(ep(8, 1, 1));
        s.sent(s.next(LATER), null, LATER);
        s.used = 7;
        s.day = "2026-12-22";
        SimklState back = SimklState.parse(s.text());
        eq(s.text(), back.text(), "round trip");
        eq(s.snapshot, back.snapshot, "snapshot");
        eq(new TreeSet<>(s.items.get("shows/100").marks), new TreeSet<>(back.items.get("shows/100").marks), "marks");
        eq(1, back.items.get("shows/100").unmapped, "unmapped");
        eq(s.ours, back.ours, "ours");
        eq(s.landed.keySet(), back.landed.keySet(), "landed");
        boolean bad = false;
        try {
            SimklState.parse("{\"account\":\"1\",\"items\":{");
        } catch (RuntimeException e) {
            bad = true;
        }
        eq(true, bad, "a damaged file is noticed");
    }
}
