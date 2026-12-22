package io.freemytv;

public final class EpisodesTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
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
        Episodes again = Episodes.parse(e.text() + "broken\n9\tx,1\n");
        eq(e.text(), again.text(), "text round trip, damaged lines skipped");
        again.set(7, 3, 4, false);
        eq(8, again.count(7), "unmarked after parse");
        again.set(5, 1, 1, true);
        again.set(5, 1, 1, false);
        eq(false, again.text().contains("5\t"), "an emptied series leaves the file");
        Episodes o = new Episodes();
        o.upTo(7, 1, 3);
        eq(null, o.last(7), "nothing opened yet");
        o.opened(7, 3, 2);
        o.opened(9, 8, 1);
        eq(2, o.season(7, numbers, counts), "the season of the episode last opened");
        Episodes back = Episodes.parse(o.text());
        eq(o.text(), back.text(), "text round trip with the last opened");
        eq(8, back.last(9)[0], "a series only opened: its season");
        eq(1, back.last(9)[1], "a series only opened: its episode");
        eq(3, back.count(7), "its marks stay");
        System.out.println("EpisodesTest: ok");
    }
}
