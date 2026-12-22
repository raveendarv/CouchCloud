package io.freemytv;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * What to tell about the series you follow: a new episode has aired since the last one known. Kept as text in
 * files/recs/new-episodes.txt, one series a line (id, the last episode known and its day, when to ask TMDB again, the
 * first untold episode and how many, name). A notice stays here until the bell has it (take), so a restart loses none.
 * Episodes are season × 10000 + episode, as in Episodes. Plain Java (tools/test.sh).
 */
final class NewEpisodes {
    static final long HOUR = 3600_000L, EVERY = 6 * HOUR, RETRY = HOUR, ENDED_EVERY = 7 * 24 * HOUR;
    static final int MAX = 60, PER_RUN = 10;   // series followed; asked about in one go
    private static final int UNKNOWN = -1;     // TMDB hasn't answered about it yet (0: nothing aired yet)

    /** An episode as TMDB gives it: `day` is its air date as midnight UTC (0: none). */
    static final class Air {
        final int season, episode;
        final long day;

        Air(int season, int episode, long day) {
            this.season = season;
            this.episode = episode;
            this.day = day;
        }

        int code() { return season * 10000 + episode; }
    }

    /** A notice: `episode` is the first new one, `count` how many there are. */
    static final class Notice {
        final int show, episode, count;
        final String title;

        Notice(int show, int episode, int count, String title) {
            this.show = show;
            this.episode = episode;
            this.count = count;
            this.title = title;
        }
    }

    private static final class Show {
        int known = UNKNOWN, first, count;
        long day, nextAt;
        String title = "";
    }

    private final Map<Integer, Show> shows = new LinkedHashMap<>();

    /**
     * An air date is a day, not an instant: it has come once it has begun both here and in UTC (what Recs.Episode.out
     * goes by). In America never the evening before; in India not hours before the "Not out yet" is gone.
     */
    static boolean aired(long day, long now, TimeZone zone) {
        return day > 0 && now + Math.min(0, zone.getOffset(now)) >= day;
    }

    /** The series followed now, as many as MAX: one no longer followed is forgotten (followed again later, it starts afresh). */
    synchronized void follow(Collection<Integer> ids) {
        shows.keySet().retainAll(ids);
        for (int id : ids) if (shows.size() < MAX && !shows.containsKey(id)) shows.put(id, new Show());
    }

    /** The series to ask TMDB about now, the longest waiting first. */
    synchronized List<Integer> due(long now) {
        List<Integer> out = new ArrayList<>();
        for (Map.Entry<Integer, Show> e : shows.entrySet()) {
            long wait = e.getValue().nextAt - now;
            if (wait <= 0 || wait > ENDED_EVERY + HOUR) out.add(e.getKey());   // further off than any wait: the clock went back
        }
        out.sort((a, b) -> Long.compare(shows.get(a).nextAt, shows.get(b).nextAt));
        return out.size() > PER_RUN ? new ArrayList<>(out.subList(0, PER_RUN)) : out;
    }

    /** TMDB couldn't say: asked again later, and what is known stays, so nothing that airs meanwhile is lost. */
    synchronized void failed(int id, boolean gone, long now) {
        Show s = shows.get(id);
        if (s != null) s.nextAt = now + (gone ? ENDED_EVERY : RETRY);
    }

    /** TMDB's answer: the last and next episodes to air (null: none), how many each season has, whether the series is over. */
    synchronized void answer(int id, String title, Air last, Air next, Map<Integer, Integer> counts, boolean ended,
            Episodes seen, long now, TimeZone zone) {
        Show s = shows.get(id);
        if (s == null) return;
        s.nextAt = now + (ended ? ENDED_EVERY : EVERY);
        s.title = title.replace('\n', ' ').replace('\t', ' ');
        // TMDB moves "next" to "last" when it gets to it: whichever is the latest whose day has come.
        Air air = null;
        for (Air a : new Air[] {last, next}) if (a != null && a.season > 0 && a.episode > 0 && aired(a.day, now, zone)) air = a;
        if (air == null) {
            if (s.known != UNKNOWN) return;
            // Nothing out, or its latest comes later today here: news when it does. A special came last: which regular
            // episode did isn't known, so there is nothing to start from yet.
            if (last == null) s.known = 0;
            else if (last.season > 0 && last.day > 0) s.known = last.code() - 1;
            return;
        }
        int before = s.known, code = air.code();
        // The same one, or an older one: TMDB took an episode back or moved it to another season.
        if (before != UNKNOWN && (code == before || (code < before && air.day <= s.day))) return;
        s.known = code;
        s.day = air.day;
        if (before == UNKNOWN || seen.seen(id, air.season, air.episode)) return;   // the first look tells nothing of the past
        int n = code < before ? 1 : Math.max(1, place(code, counts) - place(before, counts));
        if (s.count == 0) s.first = n <= air.episode ? code - n + 1 : after(before, air.season, counts);
        s.count += n;
    }

    /** The episode's place in the whole series. Some series number on across seasons (S2 E13 after S1 E12): it is the number then. */
    private static int place(int code, Map<Integer, Integer> counts) {
        int season = code / 10000, episode = code % 10000, n = episode;
        Integer own = counts.get(season);
        if (own != null && episode > own) return episode;
        for (Map.Entry<Integer, Integer> e : counts.entrySet()) if (e.getKey() > 0 && e.getKey() < season) n += e.getValue();
        return n;
    }

    /** The episode after `code`, in its season or in the next one there is. */
    private static int after(int code, int lastSeason, Map<Integer, Integer> counts) {
        int season = code / 10000;
        Integer own = counts.get(season);
        if (season > 0 && own != null && code % 10000 < own) return code + 1;
        for (int s = season + 1; s < lastSeason; s++) if (counts.containsKey(s) && counts.get(s) > 0) return s * 10000 + 1;
        return lastSeason * 10000 + 1;
    }

    synchronized List<Notice> notices() {
        List<Notice> out = new ArrayList<>();
        for (Map.Entry<Integer, Show> e : shows.entrySet()) {
            Show s = e.getValue();
            if (s.count > 0) out.add(new Notice(e.getKey(), s.first, s.count, s.title));
        }
        return out;
    }

    /** The bell takes it: false when it was taken already, or has grown since (the next look gives it whole). */
    synchronized boolean take(Notice n) {
        Show s = shows.get(n.show);
        if (s == null || s.count != n.count || s.first != n.episode) return false;
        s.first = s.count = 0;
        return true;
    }

    synchronized String text() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Integer, Show> e : shows.entrySet()) {
            Show s = e.getValue();
            out.append(e.getKey()).append('\t').append(s.known).append('\t').append(s.day).append('\t').append(s.nextAt).append('\t')
                    .append(s.first).append('\t').append(s.count).append('\t').append(s.title).append('\n');
        }
        return out.toString();
    }

    /** A damaged line is skipped: that series starts afresh. */
    static NewEpisodes parse(String text) {
        NewEpisodes out = new NewEpisodes();
        for (String line : text.split("\n")) {
            String[] p = line.split("\t", 7);
            if (p.length < 7) continue;
            try {
                Show s = new Show();
                s.known = Integer.parseInt(p[1]);
                s.day = Long.parseLong(p[2]);
                s.nextAt = Long.parseLong(p[3]);
                s.first = Integer.parseInt(p[4]);
                s.count = Integer.parseInt(p[5]);
                s.title = p[6];
                out.shows.put(Integer.parseInt(p[0]), s);
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }
}
