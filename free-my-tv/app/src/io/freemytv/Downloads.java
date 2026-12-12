package io.freemytv;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Radarr's download queue, read into what the Downloads panel shows, with what qBittorrent adds (speed, a stop that
 * Radarr can't see). No android.*: tested on the JDK by tests/java/DownloadsTest.java.
 */
final class Downloads {
    private Downloads() {}

    static final int DOWNLOADING = 0, PAUSED = 1, STALLED = 2, QUEUED = 3, IMPORTING = 4, FAILED = 5;

    /** One movie on its way. Unknown numbers are -1. */
    static final class Item {
        int id, tmdbId, year, state, secondsLeft = -1;
        long size, left, speed = -1;   // bytes, bytes, bytes a second
        String title = "", release = "", hash = "", message = "";   // message: Radarr's own words when it failed or stalled
        List<String> chips = new ArrayList<>();
        boolean inClient;   // qBittorrent answered for it: it can be paused

        int percent() {
            if (size <= 0) return state == IMPORTING ? 100 : 0;
            return (int) Math.max(0, Math.min(100, (size - left) * 100 / size));
        }

        /** Still on its way down (not importing, not failed): pause and resume make sense. */
        boolean transferring() {
            return state == DOWNLOADING || state == PAUSED || state == STALLED || state == QUEUED;
        }
    }

    /** Radarr's GET /api/v3/queue?includeMovie=true. What Radarr already imported or ignores is left out. */
    static List<Item> parse(String json) {
        Object root = Releases.json(json);
        if (!(root instanceof Map)) throw new IllegalArgumentException("not an object");
        Object records = ((Map<?, ?>) root).get("records");
        if (!(records instanceof List)) throw new IllegalArgumentException("no records");
        List<Item> out = new ArrayList<>();
        for (Object o : (List<?>) records) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            String tracked = str(m.get("trackedDownloadState")), status = str(m.get("status")), health = str(m.get("trackedDownloadStatus"));
            if (tracked.equals("imported") || tracked.equals("ignored")) continue;
            Item it = new Item();
            it.id = (int) num(m.get("id"), -1);
            if (it.id < 0) continue;
            it.release = str(m.get("title"));
            it.chips = Releases.chips(it.release);
            it.title = it.release;
            Object movie = m.get("movie");
            if (movie instanceof Map) {
                Map<?, ?> mv = (Map<?, ?>) movie;
                if (!str(mv.get("title")).isEmpty()) it.title = str(mv.get("title"));
                it.year = (int) num(mv.get("year"), 0);
                it.tmdbId = (int) num(mv.get("tmdbId"), 0);
            }
            it.size = (long) num(m.get("size"), 0);
            it.left = (long) num(m.get("sizeleft"), 0);
            it.secondsLeft = seconds(str(m.get("timeleft")));
            it.hash = str(m.get("downloadId")).toLowerCase(Locale.ROOT);
            it.message = message(m);
            boolean bad = health.equals("error") || health.equals("warning");
            if (status.equals("failed") || tracked.equals("failed") || tracked.equals("failedPending") || tracked.equals("importBlocked")
                    || status.equals("downloadClientUnavailable") || (status.equals("completed") && bad)) {
                it.state = FAILED;
            } else if (tracked.equals("importing") || tracked.equals("importPending") || status.equals("completed")) {
                it.state = IMPORTING;
            } else if (status.equals("paused")) {
                it.state = PAUSED;
            } else if (status.equals("queued") || status.equals("delay")) {
                it.state = QUEUED;
            } else if (status.equals("warning")) {   // qBittorrent's "stalled" reaches Radarr as a warning
                it.state = STALLED;
            } else {
                it.state = DOWNLOADING;
            }
            if (it.state != FAILED && it.state != STALLED) it.message = "";
            if (it.state != DOWNLOADING) it.secondsLeft = -1;
            out.add(it);
        }
        return out;
    }

    /** Radarr's reason: the first status message's first line, else errorMessage. */
    private static String message(Map<?, ?> m) {
        Object all = m.get("statusMessages");
        if (all instanceof List) {
            for (Object o : (List<?>) all) {
                if (!(o instanceof Map)) continue;
                Object lines = ((Map<?, ?>) o).get("messages");
                if (lines instanceof List) for (Object line : (List<?>) lines) if (!str(line).isEmpty()) return str(line);
                if (!str(((Map<?, ?>) o).get("title")).isEmpty()) return str(((Map<?, ?>) o).get("title"));
            }
        }
        return str(m.get("errorMessage"));
    }

    /**
     * qBittorrent's GET /api/v2/torrents/info for the same downloads (matched by hash): its speed, and its state
     * while the download is still coming down (Radarr is a poll behind, and reads a stop as "paused" late).
     */
    static void merge(List<Item> items, String torrents) {
        Object root = Releases.json(torrents);
        if (!(root instanceof List)) throw new IllegalArgumentException("not an array");
        for (Object o : (List<?>) root) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> t = (Map<?, ?>) o;
            String hash = str(t.get("hash")).toLowerCase(Locale.ROOT);
            for (Item it : items) {
                if (hash.isEmpty() || !it.hash.equals(hash)) continue;
                it.inClient = true;
                if (!it.transferring()) continue;
                double progress = num(t.get("progress"), -1);
                if (progress >= 0 && progress <= 1 && it.size > 0) it.left = Math.round(it.size * (1 - progress));
                switch (str(t.get("state"))) {
                    case "stoppedDL": case "pausedDL": it.state = PAUSED; break;   // pausedDL: qBittorrent 4
                    case "stalledDL": it.state = STALLED; break;
                    case "queuedDL": it.state = QUEUED; break;
                    case "downloading": case "forcedDL": case "metaDL": case "forcedMetaDL": it.state = DOWNLOADING; break;
                    default: break;   // checking, moving, error…: Radarr's reading stands
                }
                it.speed = it.state == DOWNLOADING ? (long) num(t.get("dlspeed"), -1) : -1;
                long eta = (long) num(t.get("eta"), -1);
                it.secondsLeft = it.state == DOWNLOADING && eta >= 0 && eta < 8640000 ? (int) eta : -1;   // 8640000: qBittorrent's "no idea"
                if (it.state != STALLED) it.message = "";
            }
        }
    }

    /** All the downloads as one percentage, by bytes; -1 when no size is known. */
    static int overall(List<Item> items) {
        long size = 0, done = 0;
        for (Item it : items) {
            if (it.size <= 0) continue;
            size += it.size;
            done += it.state == IMPORTING ? it.size : Math.max(0, it.size - it.left);
        }
        return size == 0 ? -1 : (int) Math.min(100, done * 100 / size);
    }

    /** Radarr's timeleft, "hh:mm:ss" or "d.hh:mm:ss", in seconds; -1 when it isn't one. */
    static int seconds(String timeleft) {
        String[] parts = timeleft.split(":");
        if (parts.length != 3) return -1;
        try {
            long days = 0;
            int dot = parts[0].indexOf('.');
            if (dot >= 0) {
                days = Long.parseLong(parts[0].substring(0, dot));
                parts[0] = parts[0].substring(dot + 1);
            }
            int frac = parts[2].indexOf('.');   // "00:00:05.1234567"
            if (frac >= 0) parts[2] = parts[2].substring(0, frac);
            long s = ((days * 24 + Long.parseLong(parts[0])) * 60 + Long.parseLong(parts[1])) * 60 + Long.parseLong(parts[2]);
            return s < 0 || s > Integer.MAX_VALUE ? -1 : (int) s;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Seconds as a rounded count and its unit: {n, 'm'} minutes, {n, 'h'} hours, {n, 'd'} days; under a minute is {1, 'm'}. */
    static int[] rounded(int seconds) {
        if (seconds < 90 * 60) return new int[] {Math.max(1, Math.round(seconds / 60f)), 'm'};
        if (seconds < 48 * 3600) return new int[] {Math.round(seconds / 3600f), 'h'};
        return new int[] {Math.round(seconds / 86400f), 'd'};
    }

    /** Bytes a second as "3.4 MB/s" or "620 KB/s"; "" for none. */
    static String speed(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1 << 20) return String.format(Locale.ROOT, "%.1f MB/s", bytes / (double) (1 << 20));
        return Math.max(1, bytes >> 10) + " KB/s";
    }

    /** The items of `before` that are no longer in `now` (finished, or taken out). */
    /** The queue as last seen, kept across restarts (id, TMDB id, year, name a line): what finished while the TV was off. */
    static String save(List<Item> items) {
        StringBuilder s = new StringBuilder();
        for (Item it : items) s.append(it.id).append('\t').append(it.tmdbId).append('\t').append(it.year).append('\t')
                .append(it.title.replace('\n', ' ').replace('\t', ' ')).append('\n');
        return s.toString();
    }

    static List<Item> load(String text) {
        List<Item> out = new ArrayList<>();
        for (String line : (text == null ? "" : text).split("\n")) {
            String[] p = line.split("\t", 4);
            if (p.length < 4) continue;
            try {
                Item it = new Item();
                it.id = Integer.parseInt(p[0]);
                it.tmdbId = Integer.parseInt(p[1]);
                it.year = Integer.parseInt(p[2]);
                it.title = p[3];
                out.add(it);
            } catch (NumberFormatException e) {
                // a damaged line: that download is simply not followed
            }
        }
        return out;
    }

    static List<Item> gone(List<Item> before, List<Item> now) {
        List<Item> out = new ArrayList<>();
        for (Item b : before) {
            boolean still = false;
            for (Item n : now) if (n.id == b.id) still = true;
            if (!still) out.add(b);
        }
        return out;
    }

    private static String str(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static double num(Object o, double none) {
        return o instanceof Double ? (Double) o : none;
    }
}
