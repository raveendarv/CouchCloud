package io.freemytv;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

public final class NewEpisodesTest {
    private static final long H = 3600_000L, D = 24 * H, DAY = 20_000 * D;   // DAY: 4 October 2024, midnight UTC (summer time in Los Angeles)
    private static final TimeZone INDIA = TimeZone.getTimeZone("Asia/Kolkata"), LA = TimeZone.getTimeZone("America/Los_Angeles"), UTC = TimeZone.getTimeZone("UTC");
    private static final Map<Integer, Integer> COUNTS = new HashMap<>();

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static NewEpisodes.Air air(int season, int episode, long day) {
        return new NewEpisodes.Air(season, episode, day);
    }

    private static void answer(NewEpisodes n, NewEpisodes.Air last, NewEpisodes.Air next, long now) {
        n.answer(7, "Show", last, next, COUNTS, false, new Episodes(), now, UTC);
    }

    private static NewEpisodes following(NewEpisodes.Air last, long now) {
        NewEpisodes n = new NewEpisodes();
        n.follow(Collections.singleton(7));
        answer(n, last, null, now);
        return n;
    }

    private static String told(NewEpisodes n) {
        StringBuilder s = new StringBuilder();
        for (NewEpisodes.Notice x : n.notices()) {
            s.append(x.episode).append('x').append(x.count).append(' ');
            eq(true, n.take(x), "taken once");
            eq(false, n.take(x), "not twice");
        }
        return s.toString().trim();
    }

    public static void main(String[] args) {
        COUNTS.put(0, 5);
        COUNTS.put(1, 10);
        COUNTS.put(2, 8);
        COUNTS.put(3, 6);

        // The day has come: in America not the evening before, in India not before UTC gets there.
        eq(false, NewEpisodes.aired(DAY, DAY + 7 * H - 1, LA), "Los Angeles, still the day before");
        eq(true, NewEpisodes.aired(DAY, DAY + 7 * H, LA), "Los Angeles, its day");
        eq(false, NewEpisodes.aired(DAY, DAY - H, INDIA), "India, its day but not UTC's");
        eq(true, NewEpisodes.aired(DAY, DAY, INDIA), "India, both");
        eq(false, NewEpisodes.aired(0, DAY, UTC), "no date");

        NewEpisodes n = following(air(2, 3, DAY - 7 * D), DAY - D);
        eq("", told(n), "the first look tells nothing of the past");
        answer(n, air(2, 3, DAY - 7 * D), air(2, 4, DAY), DAY - 6 * H);
        eq("", told(n), "the next one isn't out");
        answer(n, air(2, 3, DAY - 7 * D), air(2, 4, DAY), DAY + H);
        eq("20004x1", told(n), "its day came, before TMDB moved it to the last one");
        answer(n, air(2, 4, DAY), air(2, 5, DAY + 7 * D), DAY + 7 * H);
        eq("", told(n), "told once");
        n = NewEpisodes.parse(n.text());
        answer(n, air(2, 4, DAY), air(2, 5, DAY + 7 * D), DAY + 13 * H);
        eq("", told(n), "nor after a restart");
        answer(n, air(2, 4, DAY + D), null, DAY + 2 * D);
        eq("", told(n), "nor when its date moves");
        answer(n, air(2, 3, DAY - 7 * D), null, DAY + 2 * D);
        answer(n, air(2, 4, DAY + D), null, DAY + 2 * D);
        eq("", told(n), "nor when TMDB takes it back and gives it again");
        answer(n, air(2, 7, DAY + 21 * D), null, DAY + 22 * D);
        eq("20005x3", told(n), "three: one notice, from the first");
        answer(n, air(3, 2, DAY + 60 * D), null, DAY + 61 * D);
        eq("20008x3", told(n), "over a season's end");

        n = following(air(2, 8, DAY), DAY + D);
        answer(n, air(3, 6, DAY + 90 * D), null, DAY + 91 * D);
        eq("30001x6", told(n), "a whole season at once");
        n = following(air(1, 10, DAY), DAY + D);
        answer(n, air(2, 12, DAY + 90 * D), null, DAY + 91 * D);
        eq("20011x2", told(n), "numbers that go on across seasons");
        n = following(null, DAY);
        answer(n, air(1, 1, DAY + D), null, DAY + D);
        eq("10001x1", told(n), "a series that begins");
        n = following(air(2, 4, DAY + D), DAY + 20 * H);
        answer(n, air(2, 4, DAY + D), null, DAY + D);
        eq("20004x1", told(n), "followed the day before it airs");
        n = following(air(0, 3, DAY), DAY + D);
        answer(n, air(2, 4, DAY + D), null, DAY + D);
        eq("", told(n), "a special came last: starts at the next regular one");

        // Untold ones add up, and survive a restart and a failure.
        n = following(air(2, 1, DAY), DAY);
        answer(n, air(2, 2, DAY + D), null, DAY + D);
        NewEpisodes.Notice old = n.notices().get(0);
        n.failed(7, false, DAY + 2 * D);
        eq(0, n.due(DAY + 2 * D).size(), "a failure waits");
        eq(1, n.due(DAY + 2 * D + NewEpisodes.RETRY).size(), "then asks again");
        n = NewEpisodes.parse(n.text() + "junk\n9\tx\t0\t0\t0\t0\tBad\n");
        eq(1, n.notices().size(), "the notice survives a restart, junk skipped");
        eq("Show", n.notices().get(0).title, "with its name");
        answer(n, air(2, 3, DAY + 3 * D), null, DAY + 3 * D);
        eq(false, n.take(old), "grown since: not taken by the old one");
        eq("20002x2", told(n), "both in one");

        Episodes seen = new Episodes();
        seen.set(7, 2, 4, true);
        n.answer(7, "Show", air(2, 4, DAY + 4 * D), null, COUNTS, true, seen, DAY + 4 * D, UTC);
        eq("", told(n), "already watched: no news");
        eq(0, n.due(DAY + 5 * D).size(), "an ended series is asked about weekly");
        eq(1, n.due(DAY + 12 * D).size(), "but still asked");
        eq(1, n.due(DAY - 30 * D).size(), "a clock gone back doesn't stop it");

        n.follow(Collections.<Integer>emptySet());
        n.follow(Collections.singleton(7));
        answer(n, air(3, 1, DAY + 9 * D), null, DAY + 9 * D);
        eq("", told(n), "followed again: starts afresh");
        Integer[] many = new Integer[100];
        for (int i = 0; i < many.length; i++) many[i] = i + 1;
        n.follow(Arrays.asList(many));
        List<Integer> due = n.due(DAY + 9 * D);
        eq(NewEpisodes.PER_RUN, due.size(), "a few at a time");
        eq(NewEpisodes.MAX, n.text().split("\n").length, "capped");
        eq(true, n.text().contains("\n7\t") || n.text().startsWith("7\t"), "the known ones stay");
        System.out.println("NewEpisodesTest: ok");
    }
}
