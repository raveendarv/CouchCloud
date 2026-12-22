package io.freemytv;

import java.util.List;

public final class InboxTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    public static void main(String[] args) {
        long day = 24 * 3600_000L, now = 100 * day;
        List<Inbox.Note> l = Inbox.parse("", now);
        eq(0, l.size(), "empty");
        l = Inbox.add(l, Inbox.OUT, "tv:1", "Show", now - 2 * day);
        l = Inbox.add(l, Inbox.GOT, "movie:603", "The\tMatrix\n", now - day);
        eq("movie:603", l.get(0).key, "newest first");
        eq(2, Inbox.unread(l), "both unread");

        l.get(1).readAt = now - 8 * day;   // read more than a week ago: goes
        l = Inbox.parse(Inbox.write(l), now);
        eq(1, l.size(), "read a week ago is cleaned up");
        eq("The Matrix ", l.get(0).title, "tabs and newlines kept out of the text");
        eq(now - day, l.get(0).at, "time kept");

        l.get(0).readAt = now - day;   // read yesterday: stays
        eq(1, Inbox.parse(Inbox.write(l), now).size(), "read recently stays");
        eq(0, Inbox.unread(l), "read is not counted");

        l = Inbox.add(l, Inbox.GOT, "movie:603", "The Matrix", now);
        eq(1, l.size(), "same kind and title replaces");
        eq(1, Inbox.unread(l), "replaced is unread again");
        l = Inbox.add(l, Inbox.OUT, "movie:603", "The Matrix", now);
        eq(2, l.size(), "another kind is another note");

        for (int i = 0; i < Inbox.MAX + 5; i++) l = Inbox.add(l, Inbox.GOT, "movie:" + i, "M", now);
        eq(Inbox.MAX, l.size(), "capped");
        eq(0, Inbox.parse("junk\nmovie\t\t1\t0\tx\n", now).size(), "junk lines skipped");

        l = Inbox.add(Inbox.parse("", now), Inbox.OUT, "tv:7", "Show", now);
        l = Inbox.addEpisodes(l, "tv:7", "Show", 20004, 1, now);
        eq(1, l.size(), "new episodes take their reminder's place");
        l = Inbox.addEpisodes(Inbox.parse(Inbox.write(l), now), "tv:7", "Show", 20004, 1, now);
        eq(1, l.get(0).count, "told again after a restart: the same");
        l = Inbox.addEpisodes(l, "tv:7", "Show", 20005, 2, now);
        eq(1, l.size(), "one note a series");
        eq(20004, l.get(0).episode, "unread: still from the first");
        eq(3, l.get(0).count, "and they add up");
        l = Inbox.add(l, Inbox.OUT, "tv:7", "Show", now);
        eq(Inbox.NEW, l.get(0).kind, "a reminder's Out now after it says nothing more");
        l.get(0).readAt = now;
        l = Inbox.addEpisodes(l, "tv:7", "Show", 20007, 1, now);
        eq(20007, l.get(0).episode, "read: starts again");
        eq(1, l.get(0).count, "with its own count");
        System.out.println("InboxTest: ok");
    }
}
