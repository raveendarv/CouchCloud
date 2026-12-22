package io.freemytv;

public final class EpisodesTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static void simkl() {
        long one = SimklState.episode(7, 1, 1), two = SimklState.episode(7, 1, 2);
        Episodes e = new Episodes();
        e.upTo(7, 1, 2);
        e.set(7, 1, 1, true);
        e.set(7, 1, 2, false);
        e.set(7, 1, 3, false);
        java.util.Map<Long, Boolean> want = new java.util.HashMap<>();
        want.put(one, true);
        want.put(two, false);
        eq(want, e.takeChanges(), "what changed, its last word");
        eq(true, e.takeChanges().isEmpty(), "told once");
        eq(true, e.auto(7, 1, 4), "played to its end");
        eq(java.util.Collections.singletonMap(SimklState.episode(7, 1, 4), true), e.takeChanges(), "automatic marks are told too");
        e.fromSimkl(two, true);
        eq(true, e.seen(7, 1, 2), "from Simkl, though taken off by hand before");
        e.fromSimkl(one, false);
        eq(false, e.auto(7, 1, 1), "taken off on Simkl: automation leaves it alone");
        eq(true, e.takeChanges().isEmpty(), "what comes from Simkl isn't sent back");
        eq(new java.util.HashSet<>(java.util.Arrays.asList(two, SimklState.episode(7, 1, 4))), e.marks(), "all marks");
        eq(e.marks(), Episodes.parse(e.text(), 0).marks(), "after a restart");
        eq(true, Episodes.parse(e.text(), 0).takeChanges().isEmpty(), "reading the file changes nothing");
    }

    public static void main(String[] args) {
        Episodes e = new Episodes();
        int[] numbers = {1, 2, 3}, counts = {3, 2, 4};
        eq(0, e.season(7, numbers, counts), "never marked: the first season");
        e.upTo(7, 1, 3);
        eq(true, e.seen(7, 1, 2), "up to 3 marks 2");
        eq(false, e.seen(7, 2, 1), "another season stays");
        eq(false, e.seen(8, 1, 1), "another series stays");
        eq(1, e.season(7, numbers, counts), "season 1 done: season 2");
        e.set(7, 2, 1, true);
        e.set(7, 2, 2, true);
        e.set(7, 1, 2, false);
        eq(0, e.season(7, numbers, counts), "an episode unmarked: back to its season");
        eq(4, e.count(7), "count, all seasons");
        eq(2, e.count(7, 1), "count, one season");
        e.set(7, 1, 2, true);
        e.upTo(7, 3, 4);
        eq(2, e.season(7, numbers, counts), "all watched: the last season");
        Episodes again = Episodes.parse(e.text() + "broken\n9\tx,1\n", 0);
        eq(e.text() + "broken\n9\tx,1\n", again.text(), "text round trip, lines it can't read kept as they are");
        eq(0, again.count(9), "and not counted");
        again.set(7, 3, 4, false);
        eq(8, again.count(7), "unmarked after parse");
        again.set(5, 1, 1, true);
        again.set(5, 1, 1, false);
        eq(false, again.shows().contains(5), "an emptied series is no longer followed");
        eq(false, Episodes.parse(again.text(), 0).auto(5, 1, 1), "its mark taken off by hand is remembered");
        Episodes o = new Episodes();
        o.upTo(7, 1, 3);
        eq(null, o.last(7), "nothing opened yet");
        o.opened(7, 3, 2, 60_000L * 100);
        o.opened(9, 8, 1, 60_000L * 100);
        eq(2, o.season(7, numbers, counts), "the season of the episode last opened");
        Episodes back = Episodes.parse(o.text(), 0);
        eq(o.text(), back.text(), "text round trip with the last opened");
        eq(8, back.last(9)[0], "a series only opened: its season");
        eq(1, back.last(9)[1], "a series only opened: its episode");
        eq(3, back.count(7), "its marks stay");
        eq(false, back.opened(7, 1, 1, 60_000L * 99), "an older play doesn't move it");
        eq(true, back.opened(7, 1, 1, 60_000L * 101), "a later one does");
        eq(1, back.season(7, numbers, counts), "its season is finished: the next one");
        Episodes was = Episodes.parse("60625\t10001,10002\t80001\n312359\t10001\n5\t\t20003\n", 60_000L * 50);   // as saved before
        eq(2, was.count(60625), "the old format: marks");
        eq(8, was.last(60625)[0], "the old format: the last opened");
        eq(3, was.shows().size(), "the old format: every series");
        eq(true, was.text().startsWith("5\t\t20003\n60625\t10001,10002\t80001\n312359\t10001\n"), "and its lines are written the same");
        eq(false, was.opened(5, 1, 1, 60_000L * 49), "an opening saved without a time is as old as the file");
        simkl();
        System.out.println("EpisodesTest: ok");
    }
}
