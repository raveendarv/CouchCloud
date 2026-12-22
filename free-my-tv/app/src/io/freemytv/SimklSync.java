package io.freemytv;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Keeps what you watched the same on the TV and on Simkl, both ways (SimklState has the rules, Simkl the calls): one
 * import, then /sync/activities says whether anything changed, and only what changed is asked for. What you do on the TV
 * waits in files/recs/simkl-sync.json until Simkl has it. One instance, in the home screen's process; nothing here is
 * for the UI thread, disconnect() neither. Ratings and the watchlist stay TMDB's.
 */
final class SimklSync {
    static final String FILE = "simkl-sync.json";
    /** Simkl asks TV apps to look at most every 15 to 30 minutes, and only while someone is there. */
    static final long LOOK_MS = 30 * 60_000L;
    /** Our share of the 500 requests a day a free account has for all its apps, and what is always left to the others. */
    static final int DAILY = 100, LEAVE = 50;
    private static final long BLOCKED_MS = 6 * 3600_000L;
    private static final String FULL = "extended=full,full_seasons_tmdb&episode_watched_at=yes&include_all_episodes=";
    private static final String[] TYPES = {"shows", "movies", "anime"}, BLOCKS = {"tv_shows", "movies", "anime"};

    /** What went wrong last (SimklState.error), for the settings to word. */
    static final String OFFLINE = "offline", LIMIT = "limit", REFUSED = "refused", FAILED = "failed";

    /**
     * The TV's own marks (SimklState.episode and film make them). Called with this object's lock held: don't call
     * changed() from here, nor call changed() holding a lock these take.
     */
    interface Local {
        /** Everything watched; null: it can't be read now (never an empty set for that). */
        Set<Long> watched();

        /** Marks and unmarks, saved when it returns; the same change can come twice. An IOException: it comes again. */
        void apply(Set<Long> add, Set<Long> remove) throws IOException;
    }

    static final class Status {
        Simkl.State state;
        int waiting;        // marks Simkl hasn't got yet
        long synced;        // when all went well last; 0: never
        String error = "";
    }

    /** A request didn't work out; the run ends, `until` says when the next may start (0: the usual, longer each time). */
    private static final class Stop extends IOException {
        final String error;
        final long until;

        Stop(String error, long until, String why) {
            super(why);
            this.error = error;
            this.until = until;
        }
    }

    private final Simkl simkl;
    private final Local local;
    private final File file;
    private SimklState state;   // guarded by this; null: read it

    SimklSync(Simkl simkl, Local local) {
        this.simkl = simkl;
        this.local = local;
        this.file = new File(simkl.dir, FILE);
    }

    // MARK: - What the app calls

    /** You marked these watched on the TV, or took it back. The TV's own record is saved already. */
    synchronized void changed(Collection<Long> marks, boolean on) throws IOException {
        if (simkl.state() == Simkl.State.NONE) return;   // the import looks at everything anyway
        SimklState s = load();
        for (long m : marks) s.mark(m, on, simkl.time.now());
        save(s);
    }

    /** Something to send, or time to look. Ask while someone is at the TV and the line is up. */
    synchronized boolean due() {
        if (simkl.state() != Simkl.State.READY) return false;
        SimklState s = load();
        long now = simkl.time.now();
        if (blocked(s, now)) return false;
        return s.snapshot.isEmpty() || newSignIn(s) || s.due(now) || elapsed(s.checked, now);
    }

    synchronized Status status() {
        Status out = new Status();
        SimklState s = load();
        out.state = simkl.state();
        out.waiting = s.waiting();
        out.synced = s.synced;
        out.error = s.error;
        return out;
    }

    /** From any process: ends the sign-in and forgets the library. The marks on the TV stay. */
    static void disconnect(Simkl simkl) throws IOException {
        simkl.disconnect();
        File f = new File(simkl.dir, FILE);
        if (f.exists() && !f.delete()) throw new IOException("can't delete " + FILE);
    }

    private static final Object RUN = new Object();

    /**
     * Sends what waits and brings what changed. `look`: also when it isn't time yet (a "Sync now" button). True when
     * the TV's marks changed. A limit or a wait Simkl asked for is kept either way.
     */
    boolean sync(boolean look) {
        synchronized (RUN) {
            try (RandomAccessFile f = new RandomAccessFile(new File(simkl.dir, ".simkl-sync.lock"), "rw"); FileLock run = f.getChannel().tryLock()) {
                return run != null && run(look);   // null: another process is at it
            } catch (IOException e) {
                simkl.log(String.valueOf(e.getMessage()));
                return false;
            }
        }
    }

    // MARK: - One run

    private boolean run(boolean look) throws IOException {
        Simkl.Token token = simkl.token();
        long now = simkl.time.now();
        synchronized (this) {
            if (token == null) {
                state = null;
                return false;
            }
            if (token.refused || (blocked(load(), now) && !(look && load().error.equals(OFFLINE)))) return false;
        }
        boolean changed = false;
        try {
            if (newSignIn(load())) signedIn(token);
            // The import comes first: it says what Simkl has, and so what there is to send.
            boolean first = load().snapshot.isEmpty();
            if (!first) push();
            if (first || look || elapsed(load().checked, now)) {
                changed = pull(first, token);
                push();
            }
            synchronized (this) {
                SimklState s = load();
                s.failures = 0;
                s.blocked = 0;
                s.error = "";
                s.synced = simkl.time.now();
                save(s);
            }
        } catch (IOException e) {
            stopped(e);
        }
        return changed;
    }

    private synchronized void stopped(IOException e) throws IOException {
        SimklState s = load();
        long now = simkl.time.now();
        s.error = e instanceof Stop ? ((Stop) e).error : OFFLINE;
        s.failures++;
        // An import is heavy: it is tried again less often.
        s.blocked = e instanceof Stop && ((Stop) e).until > 0 ? ((Stop) e).until : now + Outbox.backoff(s.failures) * (s.snapshot.isEmpty() ? 6 : 1);
        if (s.error.equals(REFUSED)) s.blocked = 0;   // the sign-in's own state says it; a new one starts at once
        save(s);
        simkl.log(e.getMessage() + " (next try in " + Math.max(0, s.blocked - now) / 60_000 + " min)");
    }

    /** A sign-in we haven't seen: with the same account everything goes on, with another it starts over. */
    private void signedIn(Simkl.Token token) throws IOException {
        Map<?, ?> o = Simkl.map(get("/users/settings", "", in -> Releases.json(Simkl.text(in))));
        long id = Simkl.number(Simkl.map(o.get("account")), "id", 0);
        if (id <= 0) throw new Stop(FAILED, 0, "no account in the settings");
        synchronized (this) {
            SimklState s = load();
            if (!s.account.equals(String.valueOf(id))) {
                SimklState fresh = new SimklState();
                fresh.account = String.valueOf(id);
                fresh.day = s.day;
                fresh.used = s.used;
                for (SimklState.Op op : s.ops.values()) if (op.at >= token.since) fresh.ops.put(op.mark, op);
                state = s = fresh;
            }
            s.grant = token.grant;
            save(s);
        }
    }

    private void push() throws IOException {
        while (true) {
            SimklState.Batch b;
            synchronized (this) {
                SimklState s = load();
                b = s.next(simkl.time.now());
                if (b == null) return;
                s.sending(b);
                save(s);
            }
            String path = b.on ? "/sync/history" : "/sync/history/remove";
            Simkl.Answer a = call("POST", path, b.on ? "skip_auto_watching=yes" : "", b.body, in -> Releases.json(Simkl.text(in)));
            // Its lock on this account: the last write is still running there.
            if (a.code == 400 && a.error.equalsIgnoreCase("rate_limit")) {
                simkl.time.sleep(5000);
                a = call("POST", path, b.on ? "skip_auto_watching=yes" : "", b.body, in -> Releases.json(Simkl.text(in)));
            }
            boolean busy = a.error.equalsIgnoreCase("rate_limit");
            if (!a.ok() && (a.code != 400 || busy)) throw stop(a, path);
            synchronized (this) {
                SimklState s = load();
                if (a.ok()) {
                    s.sent(b, a.value, simkl.time.now());
                    simkl.log((b.on ? "sent " : "took back ") + b.ops.size() + " marks");
                } else {
                    s.rejected(b);
                    simkl.log("a request of " + b.titles + " titles refused: " + a.error);
                }
                save(s);
            }
        }
    }

    /** True when the TV's marks changed. Saves the new snapshot only when every answer came whole. */
    private boolean pull(boolean first, Simkl.Token token) throws IOException {
        // Read before the lists: what changes while they come is newer, and the next look finds it.
        String text = (String) get("/sync/activities", "", Simkl::text);
        Map<?, ?> was, is;
        synchronized (this) {
            was = first ? Simkl.map(null) : Simkl.map(Releases.json(load().snapshot));
        }
        try {
            is = Simkl.map(Releases.json(text));
        } catch (IllegalArgumentException e) {
            is = Simkl.map(null);
        }
        if (!is.containsKey("all") || (is.get("all") == null && was.get("all") != null)) throw new Stop(FAILED, 0, "a broken answer from /sync/activities");
        List<SimklState.Row> rows = new ArrayList<>();
        Map<String, Set<Integer>> ids = new HashMap<>();
        Set<String> removed = new HashSet<>();
        if (first) {
            for (String type : TYPES) list("/" + type, "", rows);
        } else if (!Objects.equals(is.get("all"), was.get("all"))) {
            boolean moved = false;
            for (int i = 0; i < TYPES.length; i++) {
                Map<?, ?> a = Simkl.map(was.get(BLOCKS[i])), b = Simkl.map(is.get(BLOCKS[i]));
                for (Object name : b.keySet()) {
                    if (Objects.equals(a.get(name), b.get(name))) continue;
                    if (name.equals("removed_from_list")) removed.add(TYPES[i]);
                    else if (!name.equals("all") && !name.equals("rated_at") && !name.equals("playback")) moved = true;
                }
            }
            String since = Simkl.text(was, "all");
            if (moved) list("", since.isEmpty() ? "" : "&date_from=" + Simkl.encode(since), rows);
            if (!removed.isEmpty()) {
                get("/sync/all-items", "extended=simkl_ids_only", in -> {
                    SimklState.read(in, (type, o) -> ids.computeIfAbsent(type, k -> new HashSet<>()).add(SimklState.simklId(o)));
                    return null;
                });
            }
        }
        synchronized (this) {
            Simkl.Token still = simkl.token();
            if (still == null || !still.grant.equals(token.grant)) throw new Stop(REFUSED, 0, "disconnected meanwhile");
            SimklState s = load();
            Set<Long> here = local.watched();
            if (here == null) throw new Stop(FAILED, 0, "the TV's own marks can't be read");
            SimklState.Plan plan;
            try {
                plan = s.merge(rows, s.gone(ids, removed), here, simkl.time.now());
                if (!plan.add.isEmpty() || !plan.remove.isEmpty()) local.apply(plan.add, plan.remove);
                s.snapshot = text;
                s.checked = simkl.time.now();
                save(s);
            } catch (IOException | RuntimeException e) {
                state = null;   // what is on disk: the next run gets the same answers and merges them again
                throw new Stop(FAILED, 0, "the marks couldn't be saved");
            }
            if (first || !rows.isEmpty() || !removed.isEmpty()) {
                simkl.log((first ? "imported " : "changed: ") + rows.size() + " titles; on the TV +" + plan.add.size() + " −" + plan.remove.size()
                        + ", " + s.waiting() + " to send");
            }
            return !plan.add.isEmpty() || !plan.remove.isEmpty();
        }
    }

    /** Reads /sync/all-items{path}; too much for one answer: by type, then by status, then only the episodes really recorded. */
    private void list(String path, String since, List<SimklState.Row> rows) throws IOException {
        if (page(path, "yes" + since, rows)) return;
        if (path.isEmpty()) {
            for (String type : TYPES) list("/" + type, since, rows);
            return;
        }
        String[] statuses = path.equals("/movies") ? new String[] {"plantowatch", "completed", "dropped"}
                : new String[] {"watching", "plantowatch", "hold", "completed", "dropped"};
        for (String status : statuses) {
            if (!page(path + "/" + status, "yes" + since, rows) && !page(path + "/" + status, "original" + since, rows)) {
                throw new Stop(FAILED, 0, "the library is too large");
            }
        }
    }

    /** False: more than one answer can hold (400 max_items). */
    private boolean page(String path, String how, List<SimklState.Row> rows) throws IOException {
        List<SimklState.Row> got = new ArrayList<>();
        Simkl.Answer a = call("GET", "/sync/all-items" + path, FULL + how, null, in -> {
            SimklState.read(in, (type, o) -> {
                SimklState.Row r = SimklState.row(type, o);
                if (r != null) got.add(r);
            });
            return null;
        });
        if (a.code == 400 && a.error.equals("max_items")) return false;
        if (!a.ok()) throw stop(a, "/sync/all-items");
        rows.addAll(got);
        return true;
    }

    private Object get(String path, String query, Simkl.Body body) throws IOException {
        Simkl.Answer a = call("GET", path, query, null, body);
        if (!a.ok()) throw stop(a, path);
        return a.value;
    }

    /** Every request of a run goes through here: it is counted, and none goes once the day's share is spent. */
    private Simkl.Answer call(String method, String path, String query, String json, Simkl.Body body) throws IOException {
        long now = simkl.time.now();
        synchronized (this) {
            SimklState s = load();
            String today = LocalDate.from(Instant.ofEpochMilli(now).atZone(NEW_YORK)).toString();
            if (!s.day.equals(today)) {
                s.day = today;
                s.used = 0;
            }
            if (s.used >= DAILY) throw new Stop(LIMIT, midnight(now), "today's share of requests is spent");
            s.used++;
        }
        Simkl.Answer a = simkl.call(method, path, query, json, body);
        if (a.code == 429 && a.error.equals("rate_limit")) {   // the per-second limit: over in a second
            simkl.time.sleep(2000);
            a = simkl.call(method, path, query, json, body);
        }
        // Said on an answer that worked: this one counts, the next has to wait for tomorrow.
        if (a.ok() && a.remaining >= 0 && a.remaining < LEAVE) {
            synchronized (this) {
                load().used = DAILY;
            }
        }
        return a;
    }

    private Stop stop(Simkl.Answer a, String path) {
        long now = simkl.time.now();
        String why = "HTTP " + a.code + " " + a.error + " on " + path;
        if (a.error.endsWith("_limit_exceeded")) {
            return new Stop(LIMIT, a.retryAfter > 0 ? now + Math.min(a.retryAfter, 86_400) * 1000 : midnight(now), why);
        }
        if (a.error.equals("signed_out") || a.error.equals("insufficient_scope")) return new Stop(REFUSED, 0, why);
        if (a.code == 412) return new Stop(FAILED, now + BLOCKED_MS, why);   // throttled, or the app is suspended
        return new Stop(FAILED, 0, why);
    }

    // MARK: - Small pieces

    /** Every allowance starts again at midnight there. */
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    static long midnight(long now) {
        return Instant.ofEpochMilli(now).atZone(NEW_YORK).toLocalDate().plusDays(1).atStartOfDay(NEW_YORK).toInstant().toEpochMilli();
    }

    /** More than two days ahead: the clock was set back since. */
    private static boolean blocked(SimklState s, long now) {
        return s.blocked > now && s.blocked - now < 2 * 86_400_000L;
    }

    private static boolean elapsed(long at, long now) {
        return now - at >= LOOK_MS || now < at;
    }

    private boolean newSignIn(SimklState s) {
        Simkl.Token t = simkl.token();
        return t != null && !t.grant.equals(s.grant);
    }

    private synchronized SimklState load() {
        if (state != null) return state;
        SimklState s = new SimklState();
        if (file.exists()) {
            try (InputStream in = new FileInputStream(file)) {
                s = SimklState.parse(Simkl.text(in));
            } catch (IOException | RuntimeException e) {   // starts over: an import only adds
                simkl.log("can't read " + FILE + ", importing again");
            }
        }
        return state = s;
    }

    private synchronized void save(SimklState s) throws IOException {
        Simkl.write(file, s.text());
    }
}
