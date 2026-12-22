package io.freemytv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The Info page's "More like this": which of TMDB's recommendations to show, and in what order. Plain Java (tested).
 * TMDB's list is good for English titles and thin for Indian ones (Leo's goes on to Hollywood heist films), so: a
 * shared genre is required, horror needs horror, and titles in the same language come first. A non-English title
 * short of matches in its own language is topped up from TMDB's discover list, the nearest mix of genres first.
 */
final class Related {
    static final int MAX = 12;           // cards in the row
    static final int SAME_WANTED = 8;    // titles in its own language before the others
    static final int POOL = 16;          // discover's titles to choose the top-up from: fewer, and a wider mix of genres is asked for
    static final int TOP_UP_BELOW = 6;   // fewer than this in its own language: ask discover for more
    private static final int HORROR = 27;
    // Drama, Comedy, Action, Thriller, Romance, Action & Adventure (series): most titles have one, so it says little
    private static final Set<Integer> EVERYDAY = new HashSet<>(java.util.Arrays.asList(18, 35, 28, 53, 10749, 10759));
    // Animation, Family (movies and series), Kids (series)
    private static final Set<Integer> CHILDREN = new HashSet<>(java.util.Arrays.asList(16, 10751, 10762));

    static final class Item {
        final int id;
        final String lang;
        final Set<Integer> genres;

        Item(int id, String lang, Set<Integer> genres) {
            this.id = id;
            this.lang = lang == null ? "" : lang;
            this.genres = genres == null ? Collections.<Integer>emptySet() : genres;
        }
    }

    /** `recs` kept, in order: not `exclude`d (itself, the collection's films, the ones you hid), sharing a genre with it. */
    static List<Item> keep(String lang, Set<Integer> genres, List<Item> recs, Set<Integer> exclude) {
        List<Item> same = new ArrayList<>(), other = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (Item it : recs) {
            if (exclude.contains(it.id) || !seen.add(it.id) || !fits(genres, it)) continue;
            (it.lang.equals(lang) ? same : other).add(it);
        }
        same.addAll(other);   // its own language first; TMDB's order within each
        return same;
    }

    /** A non-English title with fewer than TOP_UP_BELOW kept in its language: discover's list can fill the row. */
    static boolean wantsTopUp(String lang, List<Item> kept) {
        return !lang.isEmpty() && !lang.equals("en") && countIn(lang, kept) < TOP_UP_BELOW;
    }

    /**
     * What to ask discover for, the closest first; the next is asked only while the row is short: the title's three
     * leading genres together, its first telling genre alone (horror, science fiction, history: not drama or action,
     * which most films have), its first two together, its first. One genre wide open gave every Tamil film the same
     * most voted ones (Super Deluxe, Jailer); all three alone left Ponniyin Selvan with its own sequel.
     */
    static List<String> discoverQueries(Set<Integer> genres) {
        List<Integer> lead = new ArrayList<>();
        for (int g : genres) if (lead.size() < 3) lead.add(g);
        List<String> out = new ArrayList<>();
        if (lead.isEmpty()) return out;
        out.add(join(lead, lead.size()));
        for (int g : lead) {
            if (EVERYDAY.contains(g)) continue;
            if (!out.contains(String.valueOf(g))) out.add(String.valueOf(g));
            break;
        }
        for (int n = 2; n >= 1; n--) if (n < lead.size() && !out.contains(join(lead, n))) out.add(join(lead, n));
        return out;
    }

    private static String join(List<Integer> genres, int n) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < n; i++) s.append(i == 0 ? "" : ",").append(genres.get(i));
        return s.toString();
    }

    /** The nearest mix of genres first; TMDB's order (the most voted) stays among equals. */
    static void rankDiscover(Set<Integer> genres, List<Item> discover) {
        discover.sort((a, b) -> Double.compare(genreSimilarity(genres, b), genreSimilarity(genres, a)));
    }

    /** Shared genres over all of both (Jaccard); a telling genre counts double. */
    private static double genreSimilarity(Set<Integer> genres, Item item) {
        int shared = 0, all = 0;
        for (int g : genres) {
            all += weight(g);
            if (item.genres.contains(g)) shared += weight(g);
        }
        for (int g : item.genres) if (!genres.contains(g)) all += weight(g);
        return (double) shared / Math.max(1, all);
    }

    private static int weight(int genre) {
        return EVERYDAY.contains(genre) ? 1 : 2;
    }

    /** The row: its own language first (topped up from `discover` to SAME_WANTED), then the others, MAX at most. */
    static List<Item> merge(String lang, Set<Integer> genres, List<Item> kept, List<Item> discover, Set<Integer> exclude) {
        List<Item> out = new ArrayList<>();
        Set<Integer> ids = new HashSet<>(exclude);
        for (Item it : kept) if (it.lang.equals(lang) && ids.add(it.id)) out.add(it);
        for (Item it : discover) {
            if (out.size() >= SAME_WANTED) break;
            if (it.lang.equals(lang) && fits(genres, it) && ids.add(it.id)) out.add(it);
        }
        for (Item it : kept) if (!it.lang.equals(lang) && ids.add(it.id)) out.add(it);
        return out.size() > MAX ? new ArrayList<>(out.subList(0, MAX)) : out;
    }

    /** Shares a genre when known, keeps horror for horror, and avoids children's genres the title lacks. */
    static boolean fits(Set<Integer> genres, Item it) {
        if (genres.contains(HORROR) && !it.genres.contains(HORROR)) return false;
        for (int g : it.genres) if (CHILDREN.contains(g) && !genres.contains(g)) return false;
        if (genres.isEmpty() || it.genres.isEmpty()) return true;
        for (int g : it.genres) if (genres.contains(g)) return true;
        return false;
    }

    /** A film's franchise name: without its subtitle and "The" ("Resident Evil: Apocalypse" → "resident evil"). */
    static String franchise(String title) {
        String s = title == null ? "" : title;
        int colon = s.indexOf(':');
        return plain(colon > 0 ? s.substring(0, colon) : s);
    }

    /** A TMDB collection's franchise name: "The Avengers Collection", "Resident Evil (Animated) Collection". Its subtitle stays ("Batman: Knightfall"). */
    static String collection(String name) {
        return plain(plain(name).replaceAll(" collection$", "").replaceAll("\\s*\\([^)]*\\)$", ""));
    }

    private static String plain(String s) {
        s = s == null ? "" : s.trim().toLowerCase(java.util.Locale.ROOT);
        return s.startsWith("the ") ? s.substring(4) : s;
    }

    private static int countIn(String lang, List<Item> items) {
        int n = 0;
        for (Item it : items) if (it.lang.equals(lang)) n++;
        return n;
    }

    private Related() {
    }
}
