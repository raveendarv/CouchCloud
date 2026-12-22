package io.freemytv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/**
 * What the TV knows of your Simkl library, what it still has to tell Simkl, and the rules that merge the two sides.
 * No network and no files (SimklSync has those), so tests/java/SimklStateTest.java can run it.
 *
 * A mark is one watched thing in TMDB's numbering, as a long: an episode is show × 10^8 + season × 10000 + episode
 * (Episodes' code), a film is minus its id.
 *
 * The rules: the first import only adds, on both sides. After it, a mark goes from the TV only when Simkl had it in
 * `items` and a complete answer about that very title no longer does. What you did on the TV and Simkl hasn't got
 * (ops), or got a moment ago (landed), wins over any answer.
 *
 * A film taken back on the TV stays watched on Simkl: the only way to say it there is to delete the title, with the
 * person's rating. Its op is never sent; it only keeps the next answer from marking the film again.
 */
final class SimklState {
    /** How long what Simkl took keeps winning over what it answers. */
    static final long LANDED_MS = 15 * 60_000L;
    /** A mark given on the TV waits this long, so a run of them goes out in one request. */
    static final long GATHER_MS = 20_000L;
    /** Something Simkl doesn't know (yet): asked again once a day, this many times. */
    static final long UNKNOWN_MS = 24 * 3600_000L;
    static final int UNKNOWN_TRIES = 5;
    static final int MAX_TITLES = 50, MAX_EPISODES = 500;
    /** Simkl's date for "watched, I don't remember when". */
    static final String LONG_AGO = "1970-01-01T00:00:01Z";
    private static final long SHOW = 100_000_000L, YEAR_2020 = 1_577_836_800_000L;
    private static final List<String> TYPES = Arrays.asList("shows", "movies", "anime");

    static final class Op {
        final long mark;
        final boolean on;
        long at, next;   // when you did it (0: not known); when to send it
        int tries;       // how often Simkl didn't know it

        Op(long mark, boolean on, long at, long next) {
            this.mark = mark;
            this.on = on;
            this.at = at;
            this.next = next;
        }
    }

    /** One title of the library, as last answered. */
    static final class Item {
        Set<Long> marks = new HashSet<>();
        int unmapped;   // watched there, without a TMDB number
    }

    /** One title of an answer. */
    static final class Row {
        String key = "";      // type + Simkl id: "shows/2090"
        String type = "", status = "";
        Set<Long> marks = new HashSet<>();
        Set<Integer> shows = new HashSet<>();   // the TMDB series its episodes are on
        long film;            // an anime film's mark, if its TMDB id is a film's (it may be the series' instead)
        int unmapped;
        boolean complete;     // every watched episode is listed: what isn't there isn't watched
    }

    /** What to change on the TV. */
    static final class Plan {
        final Set<Long> add = new HashSet<>(), remove = new HashSet<>();
    }

    static final class Batch {
        boolean on;
        List<Op> ops = new ArrayList<>();
        int titles;
        String body;
    }

    String account = "", grant = "";   // whose library this is; the sign-in it came with (Simkl.Token.grant)
    String snapshot = "";              // /sync/activities as read before the last complete pull; "": never imported
    final Map<String, Item> items = new HashMap<>();
    final Map<Long, Op> ops = new LinkedHashMap<>(), landed = new HashMap<>();   // landed: Op.at is when it landed
    final Set<Long> ours = new HashSet<>();      // on Simkl because we sent it (or may be), not in items yet
    final Set<Long> settled = new HashSet<>();   // on the TV and not on Simkl, and it stays that way: not sent by itself
    int batch = MAX_TITLES;            // titles in a request: halved while Simkl refuses one
    long blocked, checked, synced;     // no request before; the last look at Simkl; the last time all went well
    int failures, used;                // in a row; requests on `day`
    String day = "", error = "";

    // MARK: - Marks

    static long film(int id) { return -(long) id; }

    static long episode(int show, int season, int episode) { return show * SHOW + season * 10_000L + episode; }

    static boolean isFilm(long mark) { return mark < 0; }

    /** The film's or the series' TMDB id. */
    static int id(long mark) { return (int) (mark < 0 ? -mark : mark / SHOW); }

    static int season(long mark) { return (int) (mark % SHOW / 10_000); }

    static int number(long mark) { return (int) (mark % 10_000); }

    // MARK: - What you do on the TV

    void mark(long mark, boolean on, long now) {
        Op old = ops.remove(mark);
        settled.remove(mark);
        if (!on && old != null && old.on && !has(mark)) return;   // never sent: nothing to take back
        if (!on && isFilm(mark) && listed(mark)) return;   // known from there: no answer brings it back
        ops.put(mark, new Op(mark, on, now, now + GATHER_MS));
    }

    /** Simkl has it, as far as we know. */
    boolean has(long mark) {
        return ours.contains(mark) || listed(mark);
    }

    private boolean listed(long mark) {
        for (Item i : items.values()) if (i.marks.contains(mark)) return true;
        return false;
    }

    boolean due(long now) {
        for (Op o : ops.values()) if (ready(o, now)) return true;
        return false;
    }

    private static boolean ready(Op o, long now) {
        return sends(o) && (o.next <= now || o.next - now > UNKNOWN_MS);   // or: the clock was set back
    }

    private static boolean sends(Op o) { return o.on || !isFilm(o.mark); }

    /** How many marks Simkl hasn't got yet. */
    int waiting() {
        int n = 0;
        for (Op o : ops.values()) if (sends(o)) n++;
        return n;
    }

    // MARK: - The merge

    /**
     * An answer (the library, or what changed in it) against what we had and `local`, the marks on the TV. Changes this
     * state and says what to change on the TV; what the TV has and Simkl doesn't joins the ops. `gone`: the titles
     * (keys of items) taken off the library.
     */
    Plan merge(List<Row> rows, Collection<String> gone, Set<Long> local, long now) {
        landed.values().removeIf(o -> now - o.at > LANDED_MS || now < o.at);
        Plan plan = new Plan();
        Set<Long> lost = new HashSet<>();
        Set<Integer> finished = new HashSet<>();
        for (Row r : rows) {
            Item old = items.get(r.key);
            Set<Long> before = old == null ? new HashSet<>() : old.marks, marks = new HashSet<>(r.marks);
            // An anime film only counts as one the TV already knows: its id may be the series', and mark a stranger.
            if (r.film != 0 && r.status.equals("completed")
                    && (local.contains(r.film) || before.contains(r.film) || ours.contains(r.film))) marks.add(r.film);
            for (long m : r.marks) {
                if (before.contains(m)) continue;
                if (undone(m) && isFilm(m)) {   // it stays watched there: known from now on, and not brought here
                    settled.remove(m);
                } else if (undone(m)) {   // an answer from before you took it back
                    marks.remove(m);
                    ours.add(m);
                } else {
                    plan.add.add(m);
                    settled.remove(m);
                }
            }
            for (long m : before) {
                if (marks.contains(m)) continue;
                // Not listed: only unwatched if the answer is whole, still about that series, and it isn't a numbering lost.
                boolean sure = r.complete && (isFilm(m) ? !r.status.equals("completed") : r.shows.contains(id(m)) && r.unmapped <= old.unmapped);
                if (sure) lost.add(m);
                else marks.add(m);
            }
            ours.removeAll(marks);
            for (long m : marks) if (isFilm(m) && undone(m)) ops.remove(m);   // known now: no longer needed
            if (r.type.equals("shows") && r.status.equals("completed")) finished.addAll(r.shows);
            if (marks.isEmpty() && r.unmapped == 0) {
                items.remove(r.key);
            } else {
                Item i = new Item();
                i.marks = marks;
                i.unmapped = r.unmapped;
                items.put(r.key, i);
            }
        }
        for (String key : gone) {
            Item i = items.remove(key);
            if (i != null) lost.addAll(i.marks);
        }
        Set<Long> there = new HashSet<>(ours);
        for (Item i : items.values()) there.addAll(i.marks);
        ops.values().removeIf(o -> !sends(o) && !there.contains(o.mark));   // Simkl hasn't got it: nothing can bring it back
        for (long m : lost) {
            if (there.contains(m) || redone(m)) continue;   // another title of the library (a split anime) still has it
            if (!local.contains(m)) continue;
            plan.remove.add(m);
            settled.add(m);   // should the TV keep it (a film rated on TMDB), it isn't sent back
        }
        plan.add.removeAll(local);
        for (long m : local) {
            if (there.contains(m) || ops.containsKey(m) || settled.contains(m)) continue;
            // All of it is watched there: what we don't find is only numbered differently.
            if (!isFilm(m) && finished.contains(id(m))) settled.add(m);
            else ops.put(m, new Op(m, true, 0, now));
        }
        return plan;
    }

    private boolean undone(long mark) {
        Op o = ops.containsKey(mark) ? ops.get(mark) : landed.get(mark);
        return o != null && !o.on;
    }

    private boolean redone(long mark) {
        Op o = ops.containsKey(mark) ? ops.get(mark) : landed.get(mark);
        return o != null && o.on;
    }

    /**
     * The titles we have that `ids` (the library's Simkl ids, by type) lacks, for the types where something was taken
     * off (`moved`). An empty list for a type that had several titles is not believed.
     */
    Set<String> gone(Map<String, Set<Integer>> ids, Set<String> moved) {
        Set<Integer> all = new HashSet<>();   // every type: a title can change type
        for (Set<Integer> s : ids.values()) all.addAll(s);
        Set<String> out = new HashSet<>();
        for (String type : moved) {
            Set<String> gone = new HashSet<>();
            int had = 0;
            for (String key : items.keySet()) {
                if (!key.startsWith(type + "/")) continue;
                had++;
                if (!all.contains(Integer.parseInt(key.substring(type.length() + 1)))) gone.add(key);
            }
            boolean empty = !ids.containsKey(type) || ids.get(type).isEmpty();
            if (!all.isEmpty() && !(empty && had > 1)) out.addAll(gone);
        }
        return out;
    }

    // MARK: - Sending

    /** The next request, or null: marks given or marks taken back, never both. Call sending() before it goes. */
    Batch next(long now) {
        for (boolean on : new boolean[] {true, false}) {
            Map<Integer, List<Op>> films = new LinkedHashMap<>(), shows = new LinkedHashMap<>();
            int titles = 0, count = 0;
            for (Op o : ops.values()) {
                if (o.on != on || !ready(o, now)) continue;
                Map<Integer, List<Op>> kind = isFilm(o.mark) ? films : shows;
                List<Op> title = kind.get(id(o.mark));
                if (count == MAX_EPISODES) break;
                if (title == null) {
                    if (titles == batch) continue;
                    titles++;
                    kind.put(id(o.mark), title = new ArrayList<>());
                }
                title.add(o);
                count++;
            }
            if (titles == 0) continue;
            Batch b = new Batch();
            b.on = on;
            b.titles = titles;
            for (List<Op> l : films.values()) b.ops.addAll(l);
            for (List<Op> l : shows.values()) b.ops.addAll(l);
            b.body = body(films, shows, on);
            return b;
        }
        return null;
    }

    /** Taken back, a film or a series without episodes would be deleted from the library: only episodes ever are. */
    private static String body(Map<Integer, List<Op>> films, Map<Integer, List<Op>> shows, boolean on) {
        List<Object> movies = new ArrayList<>(), series = new ArrayList<>();
        for (Map.Entry<Integer, List<Op>> e : films.entrySet()) {
            Map<String, Object> m = title(e.getKey());
            if (on) m.put("watched_at", date(e.getValue().get(0).at));
            movies.add(m);
        }
        for (Map.Entry<Integer, List<Op>> e : shows.entrySet()) {
            Map<Integer, List<Object>> seasons = new TreeMap<>();
            for (Op o : e.getValue()) {
                Map<String, Object> ep = new LinkedHashMap<>();
                ep.put("number", number(o.mark));
                if (on) ep.put("watched_at", date(o.at));
                seasons.computeIfAbsent(season(o.mark), k -> new ArrayList<>()).add(ep);
            }
            List<Object> list = new ArrayList<>();
            for (Map.Entry<Integer, List<Object>> s : seasons.entrySet()) {
                Map<String, Object> season = new LinkedHashMap<>();
                season.put("number", s.getKey());
                season.put("episodes", s.getValue());
                list.add(season);
            }
            Map<String, Object> m = title(e.getKey());
            m.put("use_tmdb_seasons", true);
            m.put("seasons", list);
            series.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (!movies.isEmpty()) out.put("movies", movies);
        if (!series.isEmpty()) out.put("shows", series);
        return json(out);
    }

    private static Map<String, Object> title(int tmdb) {
        Map<String, Object> ids = new LinkedHashMap<>(), m = new LinkedHashMap<>();
        ids.put("tmdb", String.valueOf(tmdb));
        m.put("ids", ids);
        return m;
    }

    /** A TV that hasn't got the time yet is in 1970 or its factory's year. */
    static String date(long at) {
        return at < YEAR_2020 ? LONG_AGO : Instant.ofEpochSecond(at / 1000).toString();
    }

    /** From here on Simkl may have them, whatever comes back. */
    void sending(Batch b) {
        if (b.on) for (Op o : b.ops) ours.add(o.mark);
    }

    /** Simkl took the request, except what it lists as not_found. */
    void sent(Batch b, Object answer, long now) {
        Set<Long> unknown = unknown(b, Simkl.map(Simkl.map(answer).get("not_found")));
        batch = MAX_TITLES;
        for (Op o : b.ops) {
            boolean waiting = ops.get(o.mark) == o;   // else you changed your mind meanwhile: that one is still to go
            if (b.on && unknown.contains(o.mark)) {
                ours.remove(o.mark);
                if (!waiting) continue;
                if (++o.tries >= UNKNOWN_TRIES) giveUp(o);
                else o.next = now + UNKNOWN_MS;
                continue;
            }
            if (waiting) ops.remove(o.mark);
            if (!b.on) {
                ours.remove(o.mark);
                for (Item i : items.values()) i.marks.remove(o.mark);
            }
            landed.put(o.mark, new Op(o.mark, o.on, now, 0));
        }
    }

    /** Simkl can't take the request itself: smaller ones, down to the title it doesn't like, which is given up. */
    void rejected(Batch b) {
        if (b.titles > 1) {
            batch = b.titles / 2;
            return;
        }
        for (Op o : b.ops) {
            if (b.on) ours.remove(o.mark);
            if (ops.get(o.mark) == o) giveUp(o);
        }
        batch = MAX_TITLES;
    }

    private void giveUp(Op o) {
        ops.remove(o.mark);
        if (o.on) settled.add(o.mark);
    }

    private static Set<Long> unknown(Batch b, Map<?, ?> notFound) {
        Set<Integer> films = new HashSet<>(), shows = new HashSet<>();
        Set<Long> out = new HashSet<>();
        for (Object m : list(notFound.get("movies"))) films.add(tmdb(m));
        for (Object m : list(notFound.get("shows"))) shows.add(tmdb(m));
        for (Object m : list(notFound.get("episodes"))) {
            for (Object s : list(Simkl.map(m).get("seasons"))) {
                for (Object e : list(Simkl.map(s).get("episodes"))) {
                    out.add(episode(tmdb(m), (int) Simkl.number(Simkl.map(s), "number", 0), (int) Simkl.number(Simkl.map(e), "number", 0)));
                }
            }
        }
        for (Op o : b.ops) if ((isFilm(o.mark) ? films : shows).contains(id(o.mark))) out.add(o.mark);
        return out;
    }

    // MARK: - Simkl's answers

    /**
     * Reads {"shows":[…],"movies":[…],"anime":[…]} one title at a time: a library with its episodes can be tens of MB,
     * more than a TV can hold as one text. An answer cut short, or anything else, is an IOException.
     */
    static void read(InputStream in, BiConsumer<String, Map<?, ?>> each) throws IOException {
        Reader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 16384);
        StringBuilder text = new StringBuilder();   // the title or the name being read
        String key = "";
        int depth = 0;
        boolean string = false, escaped = false, open = false, value = false;   // value: after a name's colon
        for (int n; (n = r.read()) >= 0; ) {
            char c = (char) n;
            if (depth == 0) {
                if (Character.isWhitespace(c)) continue;
                if (c != '{' || open) {
                    // Nothing, as older apps get it: null or [].
                    if (!open && (c == 'n' || c == '[')) {
                        String rest = c + new BufferedReader(r).readLine();
                        if (rest.trim().equals("null") || rest.replace(" ", "").equals("[]")) return;
                    }
                    throw new IOException("not a library");
                }
                open = true;
                depth = 1;
                continue;
            }
            if (string) {
                text.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') string = false;
                continue;
            }
            if (c == '"') {
                if (depth == 1 && value) throw new IOException("not a library");   // {"error":"…"}
                string = true;
                if (depth < 3) text.setLength(0);
                text.append(c);
            } else if (c == '{' || c == '[') {
                if (depth == 1) {
                    key = text.toString().replace("\"", "");
                    if (c != '[' || !TYPES.contains(key)) throw new IOException("not a library");
                    value = false;
                }
                if (depth == 2) text.setLength(0);
                depth++;
                text.append(c);
            } else if (c == '}' || c == ']') {
                depth--;
                text.append(c);
                if (depth == 2) {
                    try {
                        each.accept(key, Simkl.map(Releases.json(text.toString())));
                    } catch (RuntimeException e) {
                        throw new IOException("a broken title");
                    }
                    text.setLength(0);
                } else if (depth == 0) {
                    return;
                }
            } else if (depth == 1) {
                if (c != ':' && c != ',' && !Character.isWhitespace(c)) throw new IOException("not a library");
                value |= c == ':';
            } else {
                text.append(c);
            }
        }
        throw new IOException("cut short");
    }

    /** One title of /sync/all-items with extended=full,full_seasons_tmdb; null: nothing to go by. */
    static Row row(String type, Map<?, ?> o) {
        Map<?, ?> title = title(o);
        int simkl = simklId(o);
        if (simkl <= 0 || Boolean.TRUE.equals(o.get("is_rewatch"))) return null;
        Row r = new Row();
        r.type = type;
        r.key = type + "/" + simkl;
        r.status = Simkl.text(o, "status");
        int tmdb = tmdb(title);
        if (type.equals("movies")) {
            r.complete = !r.status.isEmpty() && tmdb > 0;
            if (r.status.equals("completed") && tmdb > 0) r.marks.add(film(tmdb));
            return r;
        }
        List<?> parts = list(Simkl.map(title.get("ext_ids")).get("tmdb"));
        if (tmdb > 0) r.shows.add(tmdb);
        for (Object p : parts) if (integer(Simkl.map(p).get("ext_id")) > 0) r.shows.add(integer(Simkl.map(p).get("ext_id")));
        int regular = 0;
        boolean numbered = false;
        for (Object s : list(o.get("seasons"))) {
            int season = (int) Simkl.number(Simkl.map(s), "number", -1);
            for (Object e : list(Simkl.map(s).get("episodes"))) {
                Map<?, ?> ep = Simkl.map(e), there = Simkl.map(ep.get("tmdb"));
                int s2 = (int) Simkl.number(there, "season", -1), e2 = (int) Simkl.number(there, "episode", -1);
                boolean number = s2 >= 0 && s2 < 9999 && e2 > 0 && e2 < 10_000;
                numbered |= number;
                if (Simkl.text(ep, "watched_at").isEmpty()) continue;
                if (season != 0) regular++;
                int show = part(parts, season, (int) Simkl.number(ep, "number", -1), tmdb);
                if (number && show > 0) r.marks.add(episode(show, s2, e2));
                else r.unmapped++;   // an anime episode's TVDB numbers aren't TMDB's
            }
        }
        // The count leaves the specials out, so a title without any row says nothing about them.
        long count = Simkl.number(o, "watched_episodes_count", -1);
        r.complete = !r.status.isEmpty() && count >= 0 && regular >= count;
        if (type.equals("anime") && Simkl.text(o, "anime_type").equals("movie")) {
            if (!numbered && tmdb > 0) {
                r.film = film(tmdb);
                r.complete = !r.status.isEmpty();
                r.unmapped = 0;
            }
        }
        return r;
    }

    /** The TMDB series an episode is on: the part of the title TMDB lists on its own, else the title's. */
    private static int part(List<?> parts, int season, int number, int main) {
        for (Object p : parts) {
            Map<?, ?> m = Simkl.map(p);
            List<?> seasons = list(m.get("seasons")), episodes = list(m.get("episodes"));
            for (int i = 0; i < seasons.size(); i++) {
                if (in(seasons.get(i), season) && (episodes.isEmpty() || (i < episodes.size() && in(episodes.get(i), number)))) {
                    return integer(m.get("ext_id"));
                }
            }
        }
        return main;
    }

    /** A number, or [first, last]. */
    private static boolean in(Object range, int n) {
        List<?> l = list(range);
        return l.size() == 2 ? n >= integer(l.get(0)) && n <= integer(l.get(1)) : integer(range) == n && l.isEmpty();
    }

    /** The Simkl id of a title of an ids-only answer; 0: none. */
    static int simklId(Map<?, ?> o) {
        return integer(Simkl.map(title(o).get("ids")).get("simkl"));
    }

    private static Map<?, ?> title(Map<?, ?> o) {
        for (String name : new String[] {"show", "movie", "anime"}) if (o.get(name) instanceof Map) return Simkl.map(o.get(name));
        return Simkl.map(null);
    }

    private static int tmdb(Object title) {
        return integer(Simkl.map(Simkl.map(title).get("ids")).get("tmdb"));
    }

    /** Simkl writes ids both as "1399" and as 1399. 0: none. */
    private static int integer(Object o) {
        if (o instanceof Double) return ((Double) o).intValue();
        try {
            return o instanceof String ? Integer.parseInt((String) o) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static List<?> list(Object o) {
        return o instanceof List ? (List<?>) o : new ArrayList<>();
    }

    // MARK: - On disk

    String text() {
        Map<String, Object> o = new LinkedHashMap<>(), library = new LinkedHashMap<>();
        o.put("account", account);
        o.put("grant", grant);
        o.put("snapshot", snapshot);
        for (Map.Entry<String, Item> e : items.entrySet()) library.put(e.getKey(), e.getValue().unmapped + ";" + marks(e.getValue().marks));
        o.put("items", library);
        o.put("ops", ops(ops.values()));
        o.put("landed", ops(landed.values()));
        o.put("ours", marks(ours));
        o.put("settled", marks(settled));
        o.put("batch", batch);
        o.put("blocked", blocked);
        o.put("checked", checked);
        o.put("synced", synced);
        o.put("failures", failures);
        o.put("used", used);
        o.put("day", day);
        o.put("error", error);
        return json(o);
    }

    /** Bad text: IllegalArgumentException. */
    static SimklState parse(String text) {
        Map<?, ?> o = Simkl.map(Releases.json(text));
        SimklState s = new SimklState();
        s.account = Simkl.text(o, "account");
        s.grant = Simkl.text(o, "grant");
        s.snapshot = Simkl.text(o, "snapshot");
        for (Map.Entry<?, ?> e : Simkl.map(o.get("items")).entrySet()) {
            String[] part = String.valueOf(e.getValue()).split(";", 2);
            Item i = new Item();
            i.unmapped = Integer.parseInt(part[0]);
            i.marks = marks(part[1]);
            s.items.put((String) e.getKey(), i);
        }
        for (Op op : ops(Simkl.text(o, "ops"))) s.ops.put(op.mark, op);
        for (Op op : ops(Simkl.text(o, "landed"))) s.landed.put(op.mark, op);
        s.ours.addAll(marks(Simkl.text(o, "ours")));
        s.settled.addAll(marks(Simkl.text(o, "settled")));
        s.batch = (int) Math.max(1, Simkl.number(o, "batch", MAX_TITLES));
        s.blocked = Simkl.number(o, "blocked", 0);
        s.checked = Simkl.number(o, "checked", 0);
        s.synced = Simkl.number(o, "synced", 0);
        s.failures = (int) Simkl.number(o, "failures", 0);
        s.used = (int) Simkl.number(o, "used", 0);
        s.day = Simkl.text(o, "day");
        s.error = Simkl.text(o, "error");
        return s;
    }

    /** "139900010001+9,-603": runs of marks, since most seasons are watched whole. */
    private static String marks(Set<Long> marks) {
        StringBuilder b = new StringBuilder();
        long start = 0, last = 0;
        for (long m : new TreeSet<>(marks)) {
            if (b.length() > 0 && m == last + 1) {
                last = m;
                continue;
            }
            if (last > start) b.append('+').append(last - start);
            b.append(b.length() > 0 ? "," : "").append(m);
            start = last = m;
        }
        if (last > start) b.append('+').append(last - start);
        return b.toString();
    }

    private static Set<Long> marks(String text) {
        Set<Long> out = new HashSet<>();
        for (String part : text.split(",")) {
            if (part.isEmpty()) continue;
            int plus = part.indexOf('+');
            long first = Long.parseLong(plus < 0 ? part : part.substring(0, plus));
            long more = plus < 0 ? 0 : Math.min(100_000, Long.parseLong(part.substring(plus + 1)));
            for (long i = 0; i <= more; i++) out.add(first + i);
        }
        return out;
    }

    private static String ops(Collection<Op> ops) {
        StringBuilder b = new StringBuilder();
        for (Op o : ops) b.append(b.length() > 0 ? "," : "").append(o.mark).append(o.on ? ":1:" : ":0:").append(o.at).append(':').append(o.next).append(':').append(o.tries);
        return b.toString();
    }

    private static List<Op> ops(String text) {
        List<Op> out = new ArrayList<>();
        for (String part : text.split(",")) {
            if (part.isEmpty()) continue;
            String[] f = part.split(":");
            Op o = new Op(Long.parseLong(f[0]), f[1].equals("1"), Long.parseLong(f[2]), Long.parseLong(f[3]));
            o.tries = Integer.parseInt(f[4]);
            out.add(o);
        }
        return out;
    }

    /** Maps, collections, strings, numbers and booleans as JSON (the JDK the tests run on has no org.json). */
    static String json(Object o) {
        StringBuilder b = new StringBuilder();
        json(o, b);
        return b.toString();
    }

    private static void json(Object o, StringBuilder b) {
        if (o instanceof Map) {
            b.append('{');
            String comma = "";
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                b.append(comma);
                json(e.getKey(), b);
                b.append(':');
                json(e.getValue(), b);
                comma = ",";
            }
            b.append('}');
        } else if (o instanceof Collection) {
            b.append('[');
            String comma = "";
            for (Object v : (Collection<?>) o) {
                b.append(comma);
                json(v, b);
                comma = ",";
            }
            b.append(']');
        } else if (o instanceof String) {
            String s = (String) o;
            b.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"' || c == '\\') b.append('\\').append(c);
                else if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                else b.append(c);
            }
            b.append('"');
        } else {
            b.append(o);
        }
    }
}
