package io.freemytv;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class RowsTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    public static void main(String[] args) {
        eq("trending,ta,en-movie,pan,other,mylist", Rows.withTab("trending,ta,en-movie,pan,other", "mylist"), "append to the saved order");
        eq("ta,mylist,other", Rows.withTab("ta,mylist,other", "mylist"), "keep an existing tab in place");
        eq("mylist", Rows.withTab("", "mylist"), "append to an empty setting");
        eq("", Rows.migrateMyList(""), "keep the saved all-tabs-off setting");
        eq(" \t", Rows.migrateMyList(" \t"), "keep a blank order verbatim");
        eq("ta,other,mylist", Rows.migrateMyList("ta,other"), "append to a nonblank saved order");
        eq(26f, Rows.tabPad(1000, 6, 1500, 26, 4, 10), "plenty of room");
        eq(15f, Rows.tabPad(1300, 6, 1500, 26, 4, 10), "shrink padding to fit");
        eq(10f, Rows.tabPad(1450, 6, 1500, 26, 4, 10), "keep the minimum padding");
        eq(26f, Rows.tabPad(0, 0, 1500, 26, 4, 10), "no tabs");
        eq(false, Rows.watchlistHasArt(null), "cached watchlist title without a backdrop");
        eq(false, Rows.watchlistHasArt(""), "empty TMDB backdrop");
        eq(false, Rows.watchlistHasArt("null"), "null TMDB backdrop");
        eq(true, Rows.watchlistHasArt("/image.jpg"), "watchlist title with a backdrop");
        eq(false, Rows.showEmptyWatchlist(null, false), "no successful watchlist fetch yet");
        eq(true, Rows.showEmptyWatchlist(Collections.emptyList(), false), "successful empty watchlist");
        eq(false, Rows.showEmptyWatchlist(Collections.emptyList(), true), "failed refresh of an old empty watchlist");
        eq(false, Rows.showEmptyWatchlist(Collections.singletonList("movie:1"), false), "cached titles are not an empty watchlist");

        String P = Rows.POPULAR, T = Rows.TOP, R = Rows.REC;
        eq("[3, 2, 1]", Arrays.toString(Rows.quota(6)), "a set of six");
        eq("[1, 0, 0]", Arrays.toString(Rows.quota(1)), "one left to fill");

        // Each source's share, in the candidates' order; the fourth and fifth popular wait
        List<String> srcs = Arrays.asList(P, P, P, P, P, T, T, T, R, R);
        eq(Arrays.asList(0, 1, 2, 5, 6, 8), Rows.mix(srcs, 6), "3 popular, 2 best rated, 1 recommended");
        // No recommendation and one best rated: the popular fill in
        eq(Arrays.asList(0, 1, 2, 4, 3, 5), Rows.mix(Arrays.asList(P, P, P, P, T, P), 6), "the others fill a source's share");
        eq(Arrays.asList(0, 1), Rows.mix(Arrays.asList(T, T), 6), "fewer than a set");
        eq("[4, 1, 0]", Arrays.toString(Rows.count(Arrays.asList(P, P, T, P, P))), "what each source has");

        long day = 86_400_000L, now = 1000 * day;
        eq(false, Rows.away(null, now, false), "never shown");
        eq(true, Rows.away(now - 13 * day, now, false), "shown 13 days ago");
        eq(false, Rows.away(now - 15 * day, now, false), "shown 15 days ago");
        eq(false, Rows.away(now - day, now, true), "on the watchlist");
        eq(false, Rows.away(now + day, now, false), "the clock went back");

        eq(true, Rows.good(11, 3.9, now - 400 * day, now, false), "the first 12 cards have no floor");
        eq(false, Rows.good(12, 3.9, now - 400 * day, now, false), "deeper: below 5");
        eq(true, Rows.good(12, 5.4, now - 400 * day, now, false), "deeper: a 5.4 stays");
        eq(true, Rows.good(40, 3.9, now - 400 * day, now, true), "someone you like is in it");
        eq(true, Rows.good(40, 3.9, now - 30 * day, now, false), "a new release");
        eq(true, Rows.good(40, 0, 0, now, false), "no votes yet");
        System.out.println("RowsTest: ok");
    }
}
