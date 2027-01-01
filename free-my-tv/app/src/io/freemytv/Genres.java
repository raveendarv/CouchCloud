package io.freemytv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The genre filter's choices: a few people look for, each TMDB's genres for movies and for series (their numbers differ;
 * a series has no Horror, Romance or History there, its War & Politics is War, and its Mystery stands in for Thriller).
 */
final class Genres {
    static final List<String> ALL = Arrays.asList("action", "comedy", "thriller", "crime", "horror", "romance", "family", "drama", "history", "war");
    private static final int[][] MOVIE = {{28}, {35}, {53}, {80}, {27}, {10749}, {10751}, {18}, {36}, {10752}},
            TV = {{10759}, {35}, {9648}, {80}, {}, {}, {10751, 10762}, {18}, {}, {10768}};

    private Genres() {}

    /** The ones TMDB has for `kind` ("movie", "tv" or "" for both). */
    static List<String> offered(String kind) {
        List<String> out = new ArrayList<>();
        for (String g : ALL) if (!kind.equals("tv") || !query(g, "tv").isEmpty()) out.add(g);
        return out;
    }

    /** TMDB's with_genres for any of `genres` (comma separated): "28|35", "" when `kind` has none of them. */
    static String query(String genres, String kind) {
        StringBuilder out = new StringBuilder();
        for (String g : genres.split(",")) {
            int at = ALL.indexOf(g);
            if (at >= 0) for (int id : (kind.equals("tv") ? TV : MOVIE)[at]) out.append(out.length() == 0 ? "" : "|").append(id);
        }
        return out.toString();
    }

    /** Is a title with these features ("g:28", …) of any of `genres`? No genre chosen: any title is. */
    static boolean fits(String genres, String kind, List<String> features) {
        if (genres.isEmpty()) return true;
        for (String id : query(genres, kind).split("\\|")) if (features.contains("g:" + id)) return true;
        return false;
    }
}
