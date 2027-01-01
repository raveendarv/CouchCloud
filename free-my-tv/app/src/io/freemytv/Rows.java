package io.freemytv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * The rules of a tab's row of cards: which titles make its next set, when a title you were shown may come back, and
 * what a title deep in the row needs. Plain Java (no Android): tools/test.sh runs its tests on a JDK.
 */
final class Rows {
    /** Where a title came from: what is new and popular, the best rated of all time, or TMDB's recommendations for a title you rated highly. */
    static final String POPULAR = "", TOP = "top", REC = "rec";
    /** A title that was on screen stays away this long (on every tab), twice as long each time it came back, up to 8 weeks; your watchlist has its own tab, My list. */
    static final long AWAY = 14 * 86_400_000L;
    /** Past the first NO_FLOOR cards a title needs this score, unless it is NEW or has someone you like in it. */
    static final double FLOOR = 5.0;
    static final int NO_FLOOR = 12;
    static final long NEW = 60 * 86_400_000L;

    private Rows() {}

    static String withTab(String csv, String id) {
        for (String saved : csv.split(",")) if (id.equalsIgnoreCase(saved.trim())) return csv;
        return csv.trim().isEmpty() ? id : csv + "," + id;
    }

    /** Moves a tab before the one shown before it; the ids not shown (a service that isn't connected) keep their order. */
    static void moveUp(List<String> ids, String id, List<String> shown) {
        int at = shown.indexOf(id);
        if (at <= 0) return;
        ids.remove(id);
        ids.add(ids.indexOf(shown.get(at - 1)), id);
    }

    /** The keys of `order` that `keys` has, put in that order in the slots they held; the other keys stay put. */
    static void reorder(List<String> keys, List<String> order) {
        List<Integer> slots = new ArrayList<>();
        List<String> present = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) if (order.contains(keys.get(i))) slots.add(i);
        for (String key : order) if (keys.contains(key)) present.add(key);
        for (int i = 0; i < slots.size(); i++) keys.set(slots.get(i), present.get(i));
    }

    static String migrateMyList(String saved) {
        return saved.trim().isEmpty() ? saved : withTab(saved, "mylist");
    }

    static final String WATCH = "list";

    static <T> List<T> filterListLanguage(List<T> ordered, String languages, Function<T, String> originalLanguage) {
        if (languages.isEmpty()) return ordered;
        List<T> filtered = new ArrayList<>();
        for (T title : ordered) if (speaks(languages, originalLanguage.apply(title))) filtered.add(title);
        return filtered;
    }

    /** Is `language` among the ones chosen (`languages`: TMDB codes and Languages' groups, comma separated; empty means all of them)? */
    static boolean speaks(String languages, String language) {
        if (languages.isEmpty()) return true;
        for (String choice : languages.split(",")) if (Languages.fits(choice, language)) return true;
        return false;
    }

    /** `languages` with `language` put in or taken out, in the order of `offered`; every one of them, or none, is "" (all). */
    static String toggled(String languages, String language, List<String> offered) {
        List<String> on = languages.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(languages.split(",")));
        if (!on.remove(language)) on.add(language);
        List<String> out = new ArrayList<>(offered);
        out.retainAll(on);
        return out.size() == offered.size() ? "" : String.join(",", out);
    }

    static float tabPad(float textTotal, int n, float room, float pad, float gap, float minPad) {
        if (n <= 0) return pad;
        return Math.max(minPad, Math.min(pad, (room - textTotal - (n - 1) * gap) / (2 * n)));
    }

    /**
     * The first tab in view when the tabs don't all fit in `room`: it moves only as far as it takes to show `tab` whole.
     * `widths`: the names'; `extra`: what the selected one has more (its arrow); `around`: each one's padding; `gap`: between two.
     */
    static int firstTab(float[] widths, int n, int tab, int first, float extra, float around, float gap, float room) {
        if (tabsWidth(widths, 0, n, extra, around, gap) <= room + 1) return 0;
        first = Math.max(0, Math.min(first, tab));
        while (first < tab && tabsWidth(widths, first, tab + 1, extra, around, gap) > room + 1) first++;
        return first;
    }

    private static float tabsWidth(float[] widths, int from, int to, float extra, float around, float gap) {
        float sum = extra + (to - from - 1) * gap;
        for (int i = from; i < to; i++) sum += widths[i] + around;
        return sum;
    }

    static boolean watchlistHasArt(String backdrop) {
        return backdrop != null && !backdrop.isEmpty() && !"null".equals(backdrop);
    }

    static boolean showEmptyWatchlist(List<?> fetched, boolean fetchFailed) {
        return !fetchFailed && fetched != null && fetched.isEmpty();
    }

    static boolean myListInBackoff(Long failedAt, long now) {
        return failedAt != null && now - failedAt < 60_000L;
    }

    /** Of a set of `n`: how many popular, best rated and recommended titles (6 → 3, 2, 1). */
    static int[] quota(int n) {
        int top = n / 3, rec = n / 6;
        return new int[] {n - top - rec, top, rec};
    }

    private static int source(String src) {
        return TOP.equals(src) ? 1 : REC.equals(src) ? 2 : 0;
    }

    /** How many candidates each source has (popular, best rated, recommended). */
    static int[] count(List<String> srcs) {
        int[] have = new int[3];
        for (String s : srcs) have[source(s)]++;
        return have;
    }

    /**
     * The next `n` of the candidates (their sources, in the order they'd be taken), as indices: each source's share
     * first; what a source lacks, the others fill in order.
     */
    static List<Integer> mix(List<String> srcs, int n) {
        int[] left = quota(n);
        List<Integer> out = new ArrayList<>(), spare = new ArrayList<>();
        for (int i = 0; i < srcs.size(); i++) {
            int s = source(srcs.get(i));
            if (left[s] > 0) {
                left[s]--;
                out.add(i);
            } else {
                spare.add(i);
            }
        }
        for (int i = 0; i < spare.size() && out.size() < n; i++) out.add(spare.get(i));
        return out;
    }

    /** Shown at `shownAt` (null: never), after coming back `comebacks` times from a rest: still to be kept out of new cards? */
    static boolean away(Long shownAt, long now, int comebacks) {
        return shownAt != null && now - shownAt < AWAY << Math.min(Math.max(comebacks, 0), 2) && now >= shownAt;
    }

    /**
     * How much of a picture's top is empty (0 to 1): a plain sky, a black bar. `px` is ARGB, `w` × `h`. A row is empty
     * when it has under an eighth of the detail (green, two pixels apart) of the average row of the lower half.
     */
    static float emptyTop(int[] px, int w, int h) {
        long[] detail = new long[h];
        long lower = 0;
        for (int y = 0; y < h; y++) {
            long d = 0;
            for (int x = 0, at = y * w; x + 2 < w; x += 2) d += Math.abs(((px[at + x + 2] >> 8) & 255) - ((px[at + x] >> 8) & 255));
            detail[y] = d;
            if (y >= h / 2) lower += d;
        }
        long limit = lower / Math.max(1, h - h / 2) / 8;
        int empty = 0;
        while (empty < h && detail[empty] < limit) empty++;
        return empty / (float) h;
    }

    /** May a title be the row's card number `place` (0 = first)? `score` 0 = no votes yet: not held against it. */
    static boolean good(int place, double score, long releasedAt, long now, boolean likedPerson) {
        return place < NO_FLOOR || score <= 0 || score >= FLOOR || likedPerson || (releasedAt > 0 && now - releasedAt < NEW);
    }
}
