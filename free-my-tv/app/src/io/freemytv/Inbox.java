package io.freemytv;

import java.util.ArrayList;
import java.util.List;

/**
 * The bell's notifications: a movie downloaded, a reminded title out, a series' new episodes. Kept as text in home-ui, one
 * per line (kind, title key, when, when read or 0, name); new episodes' kind also says the first and how many ("new,20004,3"). Unread ones stay until opened or cleared; read ones go a week later.
 * Plain Java (tools/test.sh).
 */
final class Inbox {
    static final String GOT = "got", OUT = "out", NEW = "new", UPDATE = "update";   // UPDATE: a newer Free My TV, key "update:1.2"
    static final long KEEP_READ_MS = 7 * 24 * 3600_000L;
    static final int MAX = 50;

    static final class Note {
        String kind, key, title;   // key: Recs.key, "movie:603"
        long at, readAt;
        int episode, count;        // NEW: the first one (season × 10000 + episode), how many
    }

    /** The saved notes, newest first, without those read more than a week before `now`. */
    static List<Note> parse(String text, long now) {
        List<Note> out = new ArrayList<>();
        for (String line : (text == null ? "" : text).split("\n")) {
            String[] p = line.split("\t", 5);
            if (p.length < 5 || p[1].indexOf(':') <= 0) continue;
            Note n = new Note();
            String[] kind = p[0].split(",");
            n.kind = kind[0];
            n.key = p[1];
            n.title = p[4];
            try {
                if (kind.length == 3) {
                    n.episode = Integer.parseInt(kind[1]);
                    n.count = Integer.parseInt(kind[2]);
                }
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
            s.append(n.kind);
            if (n.episode > 0) s.append(',').append(n.episode).append(',').append(n.count);
            s.append('\t').append(n.key).append('\t').append(n.at).append('\t').append(n.readAt).append('\t')
                    .append(n.title.replace('\n', ' ').replace('\t', ' ')).append('\n');
        }
        return s.toString();
    }

    /** A new note first; the same kind for the same title takes the old one's place, unread again. */
    static List<Note> add(List<Note> notes, String kind, String key, String title, long now) {
        if (kind.equals(OUT)) for (Note o : notes) if (o.kind.equals(NEW) && o.key.equals(key) && o.readAt == 0) return notes;   // its episode is told already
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

    /**
     * New episodes of a series: one note, in place of its reminder's "Out now" too. While it is unread, later episodes
     * add to it; the same ones told again (a restart before they were noted down as told) don't.
     */
    static List<Note> addEpisodes(List<Note> notes, String key, String title, int episode, int count, long now) {
        for (Note o : notes) {
            if (!o.kind.equals(NEW) || !o.key.equals(key) || o.readAt != 0) continue;
            count = o.episode == episode ? Math.max(o.count, count) : o.count + count;
            episode = o.episode;
        }
        List<Note> out = add(notes, NEW, key, title, now);
        out.get(0).episode = episode;
        out.get(0).count = count;
        out.removeIf(o -> o.kind.equals(OUT) && o.key.equals(key));
        return out;
    }

    /** Without the notices about versions that are installed by now (or older). The same list when there are none. */
    static List<Note> withoutOldUpdates(List<Note> notes, String installed) {
        List<Note> out = new ArrayList<>();
        for (Note o : notes) if (!o.kind.equals(UPDATE) || Version.newer(o.key.substring(o.key.indexOf(':') + 1), installed)) out.add(o);
        return out.size() == notes.size() ? notes : out;
    }

    static int unread(List<Note> notes) {
        int n = 0;
        for (Note o : notes) if (o.readAt == 0) n++;
        return n;
    }
}
