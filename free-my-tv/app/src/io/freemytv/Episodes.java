package io.freemytv;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * Which episodes of each series you watched: series (its TMDB id) → its episodes, each as season × 10000 + episode.
 * Kept as text, one series a line ("312359\t10001,10002"), in files/recs/episodes.txt, which the backup copies.
 * A third field is the episode you last opened from here ("60625\t\t80001"): where "Continue" goes on.
 * Plain Java, so tests/java/EpisodesTest.java can run it.
 */
final class Episodes {
    private final Map<Integer, TreeSet<Integer>> seen = new HashMap<>();
    private final Map<Integer, Integer> last = new HashMap<>();

    /** You opened this episode (in an app, from its panel). */
    synchronized void opened(int show, int season, int episode) {
        last.put(show, code(season, episode));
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

    synchronized void set(int show, int season, int episode, boolean on) {
        TreeSet<Integer> s = seen.get(show);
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
     * episode you last opened comes before all that.
     */
    int season(int show, int[] numbers, int[] counts) {
        int[] l = last(show);
        for (int i = 0; l != null && i < numbers.length; i++) if (numbers[i] == l[0]) return i;
        if (count(show) == 0 || numbers.length == 0) return 0;
        for (int i = 0; i < numbers.length; i++) if (count(show, numbers[i]) < counts[i]) return i;
        return numbers.length - 1;
    }

    synchronized String text() {
        StringBuilder out = new StringBuilder();
        TreeSet<Integer> shows = new TreeSet<>(seen.keySet());
        shows.addAll(last.keySet());
        for (int show : shows) {
            out.append(show).append('\t');
            boolean first = true;
            if (seen.containsKey(show)) for (int c : seen.get(show)) {
                if (!first) out.append(',');
                out.append(c);
                first = false;
            }
            if (last.containsKey(show)) out.append('\t').append(last.get(show));
            out.append('\n');
        }
        return out.toString();
    }

    /** A damaged line is skipped: the others stay. */
    static Episodes parse(String text) {
        Episodes out = new Episodes();
        for (String line : text.split("\n")) {
            String[] part = line.split("\t");
            if (part.length != 2 && part.length != 3) continue;
            try {
                int show = Integer.parseInt(part[0].trim());
                TreeSet<Integer> s = new TreeSet<>();
                for (String c : part[1].split(",")) if (part.length == 2 || !c.trim().isEmpty()) s.add(Integer.parseInt(c.trim()));
                Integer opened = part.length == 3 ? Integer.valueOf(part[2].trim()) : null;
                if (!s.isEmpty()) out.seen.put(show, s);
                if (opened != null) out.last.put(show, opened);
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }
}
