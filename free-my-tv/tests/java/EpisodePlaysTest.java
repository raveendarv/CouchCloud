package io.freemytv;

public final class EpisodePlaysTest {
    private static final long MIN = 60_000L;

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    public static void main(String[] args) {
        eq(true, EpisodePlays.done(36 * MIN, 40 * MIN), "90 %");
        eq(false, EpisodePlays.done(35 * MIN, 40 * MIN), "less");
        eq(false, EpisodePlays.done(30_000, 30_000), "an advert");
        eq(false, EpisodePlays.done(MIN, 0), "no length");

        Episodes seen = new Episodes();
        seen.set(7, 1, 1, true);
        seen.set(7, 1, 2, true);
        seen.set(7, 1, 2, false);   // by hand
        EpisodePlays p = new EpisodePlays();
        p.add(7, 1, 1, 40 * MIN, 40 * MIN, 1000 * MIN, true);
        p.add(7, 1, 2, 40 * MIN, 40 * MIN, 2000 * MIN, true);
        p.add(7, 1, 3, 39 * MIN, 40 * MIN, 3000 * MIN, true);
        p.add(7, 1, 4, 27 * MIN, 40 * MIN, 4000 * MIN, false);
        p.add(7, 1, 4, 5 * MIN, 40 * MIN, 3500 * MIN, false);   // an older source
        p.add(0, 1, 4, 5 * MIN, 40 * MIN, 5000 * MIN, true);    // series not known
        eq(true, p.apply(seen), "something changed");
        eq(false, seen.seen(7, 1, 2), "a mark taken off by hand stays off");
        eq(true, seen.seen(7, 1, 3), "played to its end: marked");
        eq(false, seen.seen(7, 1, 4), "half way: not");
        eq(4, seen.last(7)[1], "Continue is on the one played last");
        eq(13L, (p.of(7, 1, 4).duration - p.of(7, 1, 4).position) / MIN, "the latest play's time left");
        eq(true, p.of(7, 1, 4).part() > 0.67f && p.of(7, 1, 4).part() < 0.68f, "its bar");
        eq(0f, p.of(7, 1, 3).part(), "finished: no bar");
        eq(null, p.of(8, 1, 4), "another series");
        eq(false, p.apply(seen), "the same again changes nothing");

        Episodes again = Episodes.parse(seen.text(), 0);
        eq(false, p.apply(again), "nor after a restart");
        again.set(7, 1, 3, false);
        again.opened(7, 2, 1, 9000 * MIN);
        eq(false, p.apply(again), "taken off, and another opened since: left alone");
        eq(2, again.last(7)[0], "the later opening stays");
        again.set(7, 1, 2, true);
        eq(true, again.seen(7, 1, 2), "by hand it goes back on");
        System.out.println("EpisodePlaysTest: ok");
    }
}
