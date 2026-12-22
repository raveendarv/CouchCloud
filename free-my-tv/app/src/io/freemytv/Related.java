package io.freemytv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The Info page's "More like this": which of TMDB's recommendations to show, and in what order. Plain Java (tested).
 * TMDB's list is good for English titles and thin for Indian ones (Leo's goes on to Hollywood heist films), so: a
 * shared genre is required, children's genres only follow a children's title, titles in its own language come first,
 * and a non-English title short of its own language is topped up from TMDB's discover list (same language and genres).
 */
final class Related {
    static final int MAX = 12;           // cards in the row
    static final int SAME_WANTED = 8;    // titles in its own language before the others
    static final int TOP_UP_BELOW = 6;   // fewer than this in its own language: ask discover for more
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

    /** Shares a genre (when either has none, nothing to compare: kept), and no children's genre the title lacks. */
    static boolean fits(Set<Integer> genres, Item it) {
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
