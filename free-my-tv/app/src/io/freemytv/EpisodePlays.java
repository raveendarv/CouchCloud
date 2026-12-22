package io.freemytv;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * How far you got in the episodes your apps told about (Stremio's library, the TV's media sessions): the time left, the
 * bar on an episode's row, and which count as watched. Episodes are season × 10000 + episode. Plain Java (tools/test.sh).
 */
final class EpisodePlays {
    static final double DONE = 0.9;
    /** Shorter than any episode: an advert's own length, which some apps publish while it runs. */
    static final long MIN_MS = 4 * 60_000L;

    static final class Play {
        final int code;
        final long position, duration, at;

        Play(int code, long position, long duration, long at) {
            this.code = code;
            this.position = position;
            this.duration = duration;
            this.at = at;
        }

        /** 0 to 1; 0 when there's nothing to show: no length, barely started, or as good as finished. */
        float part() {
            if (duration < MIN_MS || position < duration * 0.01 || done(position, duration)) return 0;
            return (float) ((double) position / duration);
        }
    }

    private final Map<Integer, Map<Integer, Play>> shows = new HashMap<>();   // series → episode → its latest play
    private final Map<Integer, Set<Integer>> done = new HashMap<>();

    static boolean done(long position, long duration) {
        return duration >= MIN_MS && position >= duration * DONE;
    }

    /** `whole`: played to its end. Kept even when it was started again since. */
    void add(int show, int season, int episode, long position, long duration, long at, boolean whole) {
        if (show <= 0 || season <= 0 || episode <= 0 || episode >= 10000) return;
        int code = season * 10000 + episode;
        Map<Integer, Play> plays = shows.get(show);
        if (plays == null) shows.put(show, plays = new HashMap<>());
        Play old = plays.get(code);
        if (old == null || at >= old.at) plays.put(code, new Play(code, position, duration, at));
        if (!whole) return;
        Set<Integer> d = done.get(show);
        if (d == null) done.put(show, d = new HashSet<>());
        d.add(code);
    }

    /** The latest play of an episode, or null. */
    Play of(int show, int season, int episode) {
        Map<Integer, Play> plays = shows.get(show);
        return plays == null ? null : plays.get(season * 10000 + episode);
    }

    /** Marks what was played to its end, and moves "Continue" to the episode played last. True when something changed. */
    boolean apply(Episodes to) {
        boolean changed = false;
        for (Map.Entry<Integer, Set<Integer>> e : done.entrySet()) {
            for (int code : e.getValue()) changed |= to.auto(e.getKey(), code / 10000, code % 10000);
        }
        for (Map.Entry<Integer, Map<Integer, Play>> e : shows.entrySet()) {
            Play last = null;
            for (Play p : e.getValue().values()) if (last == null || p.at > last.at) last = p;
            changed |= to.opened(e.getKey(), last.code / 10000, last.code % 10000, last.at);
        }
        return changed;
    }
}
