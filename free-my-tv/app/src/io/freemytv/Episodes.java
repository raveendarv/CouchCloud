package io.freemytv;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which episodes of each series you watched: series (its TMDB id) → its episodes, each as season × 10000 + episode.
 * Kept as text, one series a line ("312359\t10001,10002"), in files/recs/episodes.txt, which the backup copies.
 * A third field is the episode you last opened ("60625\t\t80001"): where "Continue" goes on. A second line under the
 * series' negative id ("-60625\t80001\t29700000") has the marks you took off by hand, which automatic ones leave alone,
 * and the minute (since 1970) that last opening was; a version from before it reads and keeps the line as another series.
 * Plain Java, so tests/java/EpisodesTest.java can run it.
 */
final class Episodes {
    private final Map<Integer, TreeSet<Integer>> seen = new HashMap<>();
    private final Map<Integer, Integer> last = new HashMap<>();
    private final Map<Integer, TreeSet<Integer>> removed = new HashMap<>();
    private final Map<Integer, Integer> lastAt = new HashMap<>();   // minutes: an int, as the old format's third field
    private final Map<Long, Boolean> changes = new HashMap<>();   // SimklState's marks set or taken off since takeChanges()
    private final List<String> unread = new ArrayList<>();   // lines this version can't read, kept as they are

    /** This episode was opened (from its panel) or played at `at`; false when a later one is known, or nothing changed. */
    synchronized boolean opened(int show, int season, int episode, long at) {
        int minute = (int) (at / 60_000), code = code(season, episode);
        Integer before = lastAt.get(show), was = last.get(show);
        if (was != null && before != null && minute < before) return false;
        if (was != null && was == code && before != null && before == minute) return false;
        last.put(show, code);
        lastAt.put(show, minute);
        return true;
    }

    /** The episode you last opened, as {season, episode}; null: none. */
    synchronized int[] last(int show) {
        Integer c = last.get(show);
        return c == null ? null : new int[] {c / 10000, c % 10000};
    }

    private static int code(int season, int episode) {
        return season * 10000 + episode;
    }

    synchronized boolean seen(int show, int season, int episode) {
        TreeSet<Integer> s = seen.get(show);
        return s != null && s.contains(code(season, episode));
    }

    /** How many of the series you watched, all seasons. */
    synchronized int count(int show) {
        TreeSet<Integer> s = seen.get(show);
        return s == null ? 0 : s.size();
    }

    synchronized int count(int show, int season) {
        TreeSet<Integer> s = seen.get(show);
        return s == null ? 0 : s.subSet(code(season, 0), code(season + 1, 0)).size();
    }

    /** Played to its end, an app says: marked, unless you took that mark off yourself. True when it wasn't marked yet. */
    synchronized boolean auto(int show, int season, int episode) {
        TreeSet<Integer> off = removed.get(show);
        if (seen(show, season, episode) || (off != null && off.contains(code(season, episode)))) return false;
        set(show, season, episode, true);
        return true;
    }

    /** The series with a mark, or opened from here. */
    synchronized TreeSet<Integer> shows() {
        TreeSet<Integer> out = new TreeSet<>(seen.keySet());
        out.addAll(last.keySet());
        return out;
    }

    /** By hand: a mark taken off stays off (auto). */
    synchronized void set(int show, int season, int episode, boolean on) {
        if (seen(show, season, episode) != on) changes.put(SimklState.episode(show, season, episode), on);
        put(show, season, episode, on);
    }

    /** From Simkl: as by hand (auto leaves alone what was taken off there), but no change to send back. */
    synchronized void fromSimkl(long mark, boolean on) {
        put(SimklState.id(mark), SimklState.season(mark), SimklState.number(mark), on);
    }

    /** What changed on the TV since the last call: mark → watched or not. */
    synchronized Map<Long, Boolean> takeChanges() {
        Map<Long, Boolean> out = new HashMap<>(changes);
        changes.clear();
        return out;
    }

    /** Every episode watched, as SimklState's marks. */
    synchronized Set<Long> marks() {
        Set<Long> out = new HashSet<>();
        for (Map.Entry<Integer, TreeSet<Integer>> e : seen.entrySet()) for (int c : e.getValue()) out.add(SimklState.episode(e.getKey(), c / 10000, c % 10000));
        return out;
    }

    private void put(int show, int season, int episode, boolean on) {
        TreeSet<Integer> s = seen.get(show), off = removed.get(show);
        if (!on) {
            if (off == null) removed.put(show, off = new TreeSet<>());
            off.add(code(season, episode));
        } else if (off != null) {
            off.remove(code(season, episode));
            if (off.isEmpty()) removed.remove(show);
        }
        if (on) {
            if (s == null) seen.put(show, s = new TreeSet<>());
            s.add(code(season, episode));
        } else if (s != null) {
            s.remove(code(season, episode));
            if (s.isEmpty()) seen.remove(show);
        }
    }

    /** The season's episodes 1 to `episode`. */
    synchronized void upTo(int show, int season, int episode) {
        for (int e = 1; e <= episode; e++) set(show, season, e, true);
    }

    /**
     * The season to open, as an index into `numbers`: the first you haven't watched all of (`counts`: how many
     * episodes each has), the last when you watched them all; 0 for a series you never marked. The season of the
     * episode you last opened comes before all that; once it is finished, the next one that isn't.
     */
    int season(int show, int[] numbers, int[] counts) {
        int[] l = last(show);
        for (int i = 0; l != null && i < numbers.length; i++) {
            if (numbers[i] != l[0]) continue;
            for (int j = i; j < numbers.length; j++) if (count(show, numbers[j]) < counts[j]) return j;
            return i;
        }
        if (count(show) == 0 || numbers.length == 0) return 0;
        for (int i = 0; i < numbers.length; i++) if (count(show, numbers[i]) < counts[i]) return i;
        return numbers.length - 1;
    }

    synchronized String text() {
        StringBuilder out = new StringBuilder();
        for (int show : shows()) line(out, show, seen.get(show), last.get(show));
        TreeSet<Integer> more = new TreeSet<>(removed.keySet());
        more.addAll(lastAt.keySet());
        for (int show : more) line(out, -show, removed.get(show), lastAt.get(show));
        for (String line : unread) out.append(line).append('\n');
        return out.toString();
    }

    private static void line(StringBuilder out, int id, TreeSet<Integer> codes, Integer third) {
        out.append(id).append('\t');
        boolean first = true;
        if (codes != null) for (int c : codes) {
            if (!first) out.append(',');
            out.append(c);
            first = false;
        }
        if (third != null) out.append('\t').append(third);
        out.append('\n');
    }

    /** A line that can't be read is kept for later: the others count. `savedAt`: the time of openings saved without one. */
    static Episodes parse(String text, long savedAt) {
        Episodes out = new Episodes();
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] part = line.split("\t");
            try {
                if (part.length != 2 && part.length != 3) throw new NumberFormatException();
                int show = Integer.parseInt(part[0].trim());
                TreeSet<Integer> s = new TreeSet<>();
                for (String c : part[1].split(",")) if (part.length == 2 || !c.trim().isEmpty()) s.add(Integer.parseInt(c.trim()));
                Integer third = part.length == 3 ? Integer.valueOf(part[2].trim()) : null;
                if (!s.isEmpty()) (show < 0 ? out.removed : out.seen).put(Math.abs(show), s);
                if (third != null) (show < 0 ? out.lastAt : out.last).put(Math.abs(show), third);
            } catch (NumberFormatException e) {
                out.unread.add(line);
            }
        }
        for (int show : out.last.keySet()) if (!out.lastAt.containsKey(show)) out.lastAt.put(show, (int) (savedAt / 60_000));
        return out;
    }
}
