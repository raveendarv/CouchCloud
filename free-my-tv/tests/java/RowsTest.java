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
        List<String> newestFirst = Arrays.asList("c", "b", "a");
        eq(Arrays.asList("c", "a"), Rows.filterListLanguage(newestFirst, "ta", title -> title.equals("b") ? "en" : "ta"), "Tamil titles stay newest first");
        eq(Arrays.asList("c", "b", "a"), Rows.filterListLanguage(newestFirst, "en,ta", title -> title.equals("b") ? "en" : "ta"), "two languages together");
        eq("28|35", Genres.query("action,comedy", "movie"), "any of the genres, by TMDB's numbers");
        eq("10759", Genres.query("action,horror", "tv"), "a series has no Horror on TMDB");
        eq("18|36", Genres.query("drama,history", "movie"), "History is a film genre");
        eq(false, Genres.offered("tv").contains("history"), "and not a series one");
        eq("10768", Genres.query("war", "tv"), "a series has War & Politics for War");
        eq(false, Genres.offered("tv").contains("horror"), "so it isn't offered for series");
        eq(true, Genres.fits("", "tv", new java.util.ArrayList<>()), "no genre chosen: any title");
        eq(true, Genres.fits("horror,crime", "tv", Arrays.asList("l:ta", "g:80")), "one of them is enough");
        eq(false, Genres.fits("horror", "tv", Arrays.asList("g:80")), "none of them");
        List<String> offered = Arrays.asList("en", "ta", "te");
        eq("te", Rows.toggled("", "te", offered), "the first language chosen narrows to it");
        eq("ta,te", Rows.toggled("te", "ta", offered), "another joins it, in the offered order");
        eq("te", Rows.toggled("ta,te", "ta", offered), "again takes it out");
        eq("", Rows.toggled("te", "te", offered), "none left is all");
        eq("", Rows.toggled("ta,te", "en", offered), "every one is all");
        eq(true, Rows.speaks("", "hi"), "no choice: any language");
        eq(false, Rows.speaks("ta,te", "hi"), "not among the chosen");
        eq(true, Rows.speaks(Languages.SOUTH, "kn"), "a group takes its languages");
        eq(false, Rows.speaks(Languages.SOUTH, "hi"), "and no other");
        eq(true, Rows.speaks(Languages.INTL + ",ta", "ko"), "International: every language that isn't India's");
        eq(false, Rows.speaks(Languages.INTL, "hi"), "not India's");
        eq(true, Rows.speaks(Languages.INTL + ",ta", "ta"), "beside a language");
        eq(Arrays.asList("ta", "te", "ml", "kn", "hi"), Languages.asked(Languages.SOUTH + ",ta,hi"), "a group's languages once, then the others");
        eq(0, Languages.asked(Languages.INTL).size(), "International alone asks TMDB for no language");
        eq(0, Languages.asked("").size(), "no choice: none to ask for");
        eq(Arrays.asList("c", "b", "a"), Rows.filterListLanguage(newestFirst, "", title -> title.equals("b") ? "en" : "ta"), "all languages restore the whole row");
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
        long fetchFailedAt = 12_000;
        eq(true, Rows.myListInBackoff(fetchFailedAt, 12_000), "a failed personal list does not retry immediately");
        eq(true, Rows.myListInBackoff(fetchFailedAt, 71_999), "OK cannot retry that side before a minute");
        eq(false, Rows.myListInBackoff(fetchFailedAt, 72_000), "the failed side can retry after a minute");
        eq(false, Rows.myListInBackoff(null, 12_000), "the other side can still fetch");

        java.util.List<String> ids = new java.util.ArrayList<>(Arrays.asList("trending", "library", "ta", "mylist"));
        Rows.moveUp(ids, "ta", Arrays.asList("trending", "ta", "mylist"));   // My library isn't shown: over it, in one step
        eq(Arrays.asList("ta", "trending", "library", "mylist"), ids, "a tab moves before the one shown before it");
        Rows.moveUp(ids, "ta", Arrays.asList("ta", "trending", "mylist"));
        eq(Arrays.asList("ta", "trending", "library", "mylist"), ids, "the first stays");
        eq("ta,en-movie,library", Rows.withTab("ta,en-movie", "library"), "My library joins after the saved tabs");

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
        eq(false, Rows.away(null, now, 0), "never shown");
        eq(true, Rows.away(now - 13 * day, now, 0), "shown 13 days ago");
        eq(false, Rows.away(now - 15 * day, now, 0), "shown 15 days ago");
        eq(true, Rows.away(now - 15 * day, now, 1), "came back once: four weeks");
        eq(false, Rows.away(now - 29 * day, now, 1), "came back once, 29 days ago");
        eq(true, Rows.away(now - 55 * day, now, 2), "came back twice: eight weeks");
        eq(false, Rows.away(now - 57 * day, now, 9), "eight weeks at most");
        eq(false, Rows.away(now + day, now, 0), "the clock went back");

        eq(true, Rows.good(11, 3.9, now - 400 * day, now, false), "the first 12 cards have no floor");
        eq(false, Rows.good(12, 3.9, now - 400 * day, now, false), "deeper: below 5");
        eq(true, Rows.good(12, 5.4, now - 400 * day, now, false), "deeper: a 5.4 stays");
        eq(true, Rows.good(40, 3.9, now - 400 * day, now, true), "someone you like is in it");
        eq(true, Rows.good(40, 3.9, now - 30 * day, now, false), "a new release");
        eq(true, Rows.good(40, 0, 0, now, false), "no votes yet");
        int[] sky = new int[40 * 20];   // 12 flat rows, then 8 of stripes
        for (int y = 12; y < 20; y++) for (int x = 0; x < 40; x++) sky[y * 40 + x] = (x / 2) % 2 == 0 ? 0xFFFFFFFF : 0xFF000000;
        eq(0.6f, Rows.emptyTop(sky, 40, 20), "the sky over the people");
        for (int x = 0; x < 40; x++) sky[x] = (x / 2) % 2 == 0 ? 0xFFFFFFFF : 0xFF000000;
        eq(0f, Rows.emptyTop(sky, 40, 20), "something at the very top");
        System.out.println("RowsTest: ok");
    }
}
