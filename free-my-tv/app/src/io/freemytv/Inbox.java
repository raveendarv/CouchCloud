package io.freemytv;

import java.util.ArrayList;
import java.util.List;

/**
 * The bell's notifications: a movie downloaded, a reminded title out. Kept as text in home-ui, one per line
 * (kind, title key, when, when read or 0, name). Unread ones stay until opened or cleared; read ones go a week later.
 * Plain Java (tools/test.sh).
 */
final class Inbox {
    static final String GOT = "got", OUT = "out";
    static final long KEEP_READ_MS = 7 * 24 * 3600_000L;
    static final int MAX = 50;

    static final class Note {
        String kind, key, title;   // key: Recs.key, "movie:603"
        long at, readAt;
    }

    /** The saved notes, newest first, without those read more than a week before `now`. */
    static List<Note> parse(String text, long now) {
        List<Note> out = new ArrayList<>();
        for (String line : (text == null ? "" : text).split("\n")) {
            String[] p = line.split("\t", 5);
            if (p.length < 5 || p[1].indexOf(':') <= 0) continue;
            Note n = new Note();
            n.kind = p[0];
            n.key = p[1];
            n.title = p[4];
            try {
                n.at = Long.parseLong(p[2]);
                n.readAt = Long.parseLong(p[3]);
            } catch (NumberFormatException e) {
                continue;
            }
            if (n.readAt > 0 && now - n.readAt > KEEP_READ_MS) continue;
            if (out.size() < MAX) out.add(n);
        }
        return out;
    }

    static String write(List<Note> notes) {
        StringBuilder s = new StringBuilder();
        for (Note n : notes) {
            s.append(n.kind).append('\t').append(n.key).append('\t').append(n.at).append('\t').append(n.readAt).append('\t')
                    .append(n.title.replace('\n', ' ').replace('\t', ' ')).append('\n');
        }
        return s.toString();
    }

    /** A new note first; the same kind for the same title takes the old one's place, unread again. */
    static List<Note> add(List<Note> notes, String kind, String key, String title, long now) {
        List<Note> out = new ArrayList<>();
        Note n = new Note();
        n.kind = kind;
        n.key = key;
        n.title = title == null ? "" : title;
        n.at = now;
        out.add(n);
        for (Note o : notes) if (out.size() < MAX && !(o.kind.equals(kind) && o.key.equals(key))) out.add(o);
        return out;
    }

    static int unread(List<Note> notes) {
        int n = 0;
        for (Note o : notes) if (o.readAt == 0) n++;
        return n;
    }
}
