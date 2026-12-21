package io.freemytv;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Run by tools/test.sh: the download queue's logic, then its calls against a fake Radarr and a fake qBittorrent. */
public class DownloadsTest {
    private static int failures;

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    private static final String A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    private static String record(int id, String status, String tracked, String health, String more) {
        return "{\"id\":" + id + ",\"movieId\":5,\"title\":\"Some.Movie.2019.1080p.BluRay.x264.DTS-GRP\",\"status\":\"" + status
            + "\",\"trackedDownloadState\":\"" + tracked + "\",\"trackedDownloadStatus\":\"" + health + "\",\"size\":1000,\"sizeleft\":750,"
            + "\"timeleft\":\"01:02:03\",\"protocol\":\"torrent\",\"movie\":{\"title\":\"Some Movie\",\"year\":2019,\"tmdbId\":77}" + more + "}";
    }

    private static String queue(String... records) {
        return "{\"page\":1,\"totalRecords\":" + records.length + ",\"records\":[" + String.join(",", records) + "]}";
    }

    private static int state(String status, String tracked, String health) {
        List<Downloads.Item> l = Downloads.parse(queue(record(1, status, tracked, health, "")));
        return l.isEmpty() ? -1 : l.get(0).state;
    }

    private static List<String> guids(List<Releases.Row> rows) {
        List<String> g = new ArrayList<>();
        for (Releases.Row r : rows) g.add(r.guid);
        return g;
    }

    public static void main(String[] args) throws Exception {
        // Release names as chips.
        eq("[1080p, WEB-DL, H.264, DD+ 5.1]", Releases.chips("The.Matrix.1999.1080p.WEB-DL.DDP5.1.H.264-GRP").toString(), "chips: scene name");
        eq("[1080p, BluRay, 5.1]", Releases.chips("Kaithi (2019) [1080p] [BluRay] [5.1] [YTS.MX]").toString(), "chips: bracket name");
        eq("[4K, Remux, Dolby Vision, HDR, HEVC, TrueHD 7.1]", Releases.chips("Movie.2025.UHD.BluRay.2160p.TrueHD.Atmos.7.1.DV.HDR.HEVC.REMUX-GRP".replace("Atmos.", "")).toString(), "chips: remux");
        eq("[1080p, WEBRip, HEVC, AAC 5.1, Tamil, Telugu]", Releases.chips("Movie (2024) 1080p WEBRip x265 AAC 5.1 [Tamil + Telugu]").toString(), "chips: two languages");
        eq("[720p, CAM, H.264, Multi]", Releases.chips("Movie 2025 720p HDCAM x264 Tamil Telugu Hindi").toString(), "chips: three languages");
        eq("[1080p, WEB-DL]", Releases.chips("Cam.2018.1080p.WEB.h263").toString(), "chips: a title that is a source word");
        eq("[]", Releases.chips("Some Movie").toString(), "chips: nothing known");
        eq("[]", Releases.chips(null).toString(), "chips: null");

        // Filter, sort and the suggestion.
        List<Releases.Row> rows = Releases.parse(ReleasesTest.SAMPLE, 60);
        Releases.Row best = Releases.best(rows);
        String magnet = "magnet:?xt=urn:btih:ABC&dn=a\"b";
        eq(magnet, best == null ? null : best.guid, "best: the most seeders, even what Radarr rejects");
        eq(magnet, Releases.view(rows, "", "", "", "", Releases.BEST).get(0).guid, "view: best first");
        List<Releases.Row> godzilla = Releases.parse("["
            + "{\"guid\":\"cam\",\"title\":\"Godzilla Minus One 2023 1080p HDCAM English\",\"seeders\":900,\"protocol\":\"torrent\",\"ageHours\":10},"
            + "{\"guid\":\"old\",\"title\":\"Godzilla Minus One 2023 1080p BluRay English\",\"seeders\":170,\"protocol\":\"torrent\",\"ageHours\":9000},"
            + "{\"guid\":\"new\",\"title\":\"Godzilla Minus One 2023 1080p WEB-DL Dual\",\"seeders\":170,\"protocol\":\"torrent\",\"ageHours\":900,\"rejected\":true},"
            + "{\"guid\":\"jp\",\"title\":\"Godzilla Minus One 2023 2160p BluRay\",\"seeders\":60,\"protocol\":\"torrent\",\"languages\":[{\"name\":\"Japanese\"}]},"
            + "{\"guid\":\"bare\",\"title\":\"Godzilla Minus One 2023 1080p BluRay\",\"seeders\":40,\"protocol\":\"torrent\"},"
            + "{\"guid\":\"ta\",\"title\":\"Godzilla Minus One 2023 720p WEBRip Tamil\",\"seeders\":20,\"protocol\":\"torrent\"}]", 60);
        eq("new", Releases.best(godzilla).guid, "best: no CAM; a tie goes to the newest");
        eq("[new, cam, old]", guids(Releases.view(godzilla, "", "", "English", "Japanese", Releases.BEST)).toString(), "view: English and Multi, best first");
        eq("[new, jp, bare]", guids(Releases.view(godzilla, "", "", "Japanese", "Japanese", Releases.SEEDERS)).toString(), "view: original: Radarr's languages, Multi, and names without a language");
        eq("[cam, new, old, jp, bare, ta]", guids(Releases.view(godzilla, "", "", "", "", Releases.NEWEST)).toString(), "view: newest first, unknown ages last");
        eq("[new, ta]", guids(Releases.view(godzilla, "", "", "Tamil", "Japanese", Releases.SEEDERS)).toString(), "view: Tamil and Multi only");
        eq("[4K, BluRay, Japanese]", Releases.view(godzilla, "4K", "", "", "", Releases.SEEDERS).get(0).chips.toString(), "chips: Radarr's language");
        eq(true, Releases.view(rows, "", "", "", "", Releases.BEST).get(rows.size() - 1).rejected, "view: rejected last");
        eq(rows.size(), Releases.view(rows, "", "", "", "", Releases.SEEDERS).size(), "view: all");
        for (Releases.Row r : Releases.view(rows, "720p", "", "", "", Releases.SMALLEST)) eq("720p", r.resolution(), "view: only 720p");
        List<Releases.Row> yts = Releases.view(rows, "", "yts", "", "", Releases.BEST);
        eq(1, yts.size(), "view: only YTS (any case)");
        eq("YTS", yts.get(0).indexer, "view: the YTS row");
        eq(0, Releases.view(rows, "720p", "yts", "", "", Releases.BEST).size(), "view: site and resolution together");
        List<Releases.Row> small = Releases.view(rows, "", "", "", "", Releases.SMALLEST);
        for (int i = 1; i < small.size(); i++) {
            if (small.get(i).bytes > 0 && small.get(i - 1).bytes > small.get(i).bytes) eq("ascending", "not", "view: smallest first");
        }

        // The queue as last seen, across a restart.
        Downloads.Item kept = new Downloads.Item();
        kept.id = 7; kept.tmdbId = 603; kept.year = 1999; kept.title = "The\tMatrix";
        List<Downloads.Item> back = Downloads.load(Downloads.save(java.util.Arrays.asList(kept)) + "junk\nx\t1\t2\ty\n");
        eq(1, back.size(), "load: one kept, junk skipped");
        eq(603, back.get(0).tmdbId, "load: TMDB id");
        eq("The Matrix", back.get(0).title, "load: name without its tab");
        eq(1, Downloads.gone(back, new java.util.ArrayList<Downloads.Item>()).size(), "a kept download gone from the queue is noticed");

        // The queue's states.
        eq(Downloads.DOWNLOADING, state("downloading", "downloading", "ok"), "state: downloading");
        eq(Downloads.PAUSED, state("paused", "downloading", "ok"), "state: paused");
        eq(Downloads.QUEUED, state("queued", "downloading", "ok"), "state: queued");
        eq(Downloads.QUEUED, state("delay", "downloading", "ok"), "state: delayed");
        eq(Downloads.STALLED, state("warning", "downloading", "warning"), "state: stalled");
        eq(Downloads.IMPORTING, state("completed", "importPending", "ok"), "state: waiting to import");
        eq(Downloads.IMPORTING, state("completed", "importing", "ok"), "state: importing");
        eq(Downloads.FAILED, state("completed", "importPending", "warning"), "state: can't import");
        eq(Downloads.FAILED, state("completed", "importBlocked", "warning"), "state: import blocked");
        eq(Downloads.FAILED, state("failed", "downloading", "ok"), "state: failed");
        eq(Downloads.FAILED, state("downloadClientUnavailable", "downloading", "ok"), "state: no download client");
        eq(-1, state("completed", "imported", "ok"), "state: imported leaves the list");
        eq(-1, state("completed", "ignored", "ok"), "state: ignored leaves the list");

        List<Downloads.Item> items = Downloads.parse(queue(
            record(1, "downloading", "downloading", "ok", ",\"downloadId\":\"" + A.toUpperCase() + "\""),
            record(2, "completed", "importBlocked", "warning", ",\"downloadId\":\"" + B + "\",\"errorMessage\":\"e\",\"statusMessages\":[{\"title\":\"t\",\"messages\":[\"No files found are eligible for import\"]}]"),
            "{\"id\":3,\"title\":\"Unknown.Release\",\"status\":\"downloading\",\"trackedDownloadState\":\"downloading\",\"trackedDownloadStatus\":\"ok\"}"));
        Downloads.Item one = items.get(0);
        eq("Some Movie", one.title, "item: the movie's title");
        eq(2019, one.year, "item: year");
        eq(77, one.tmdbId, "item: tmdb id");
        eq(25, one.percent(), "item: percent");
        eq(3723, one.secondsLeft, "item: time left");
        eq(A, one.hash, "item: hash in lower case");
        eq("[1080p, BluRay, H.264, DTS]", one.chips.toString(), "item: chips");
        eq("No files found are eligible for import", items.get(1).message, "item: Radarr's reason");
        eq("Unknown.Release", items.get(2).title, "item: no movie, the release's name");
        eq(0, items.get(2).percent(), "item: no size");
        eq(25, Downloads.overall(items), "overall: by bytes, sizes unknown left out");
        eq(-1, Downloads.overall(new ArrayList<Downloads.Item>()), "overall: nothing");

        // qBittorrent's side.
        Downloads.merge(items, "[{\"hash\":\"" + A + "\",\"state\":\"stoppedDL\",\"progress\":0.5,\"dlspeed\":0,\"eta\":8640000},"
            + "{\"hash\":\"" + B + "\",\"state\":\"stoppedUP\",\"progress\":1,\"dlspeed\":0,\"eta\":8640000}]");
        eq(Downloads.PAUSED, one.state, "merge: stopped is paused");
        eq(50, one.percent(), "merge: its progress");
        eq(-1, one.secondsLeft, "merge: no time left while paused");
        eq(true, one.inClient, "merge: known to the client");
        eq(Downloads.FAILED, items.get(1).state, "merge: a failed import stays failed");
        eq(false, items.get(2).inClient, "merge: no hash, not matched");
        Downloads.merge(items, "[{\"hash\":\"" + A + "\",\"state\":\"forcedDL\",\"progress\":0.5,\"dlspeed\":3565158,\"eta\":120}]");
        eq(Downloads.DOWNLOADING, one.state, "merge: forced is downloading");
        eq(3565158L, one.speed, "merge: speed");
        eq(120, one.secondsLeft, "merge: eta");
        try {
            Downloads.merge(items, "{}");
            eq("IllegalArgumentException", "none", "merge: not an array");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            Downloads.parse("[]");
            eq("IllegalArgumentException", "none", "parse: not an object");
        } catch (IllegalArgumentException expected) {
            // ok
        }

        // Numbers as words' raw material.
        eq(36858, Downloads.seconds("10:14:18"), "seconds: hh:mm:ss");
        eq(93784, Downloads.seconds("1.02:03:04"), "seconds: with days");
        eq(5, Downloads.seconds("00:00:05.1234567"), "seconds: with a fraction");
        eq(-1, Downloads.seconds(""), "seconds: empty");
        eq(-1, Downloads.seconds("soon"), "seconds: words");
        eq("[1, 109]", java.util.Arrays.toString(Downloads.rounded(20)), "rounded: under a minute");
        eq("[16, 109]", java.util.Arrays.toString(Downloads.rounded(950)), "rounded: minutes");
        eq("[11, 104]", java.util.Arrays.toString(Downloads.rounded(39600)), "rounded: hours");
        eq("[3, 100]", java.util.Arrays.toString(Downloads.rounded(259200)), "rounded: days");
        eq("3.4 MB/s", Downloads.speed(3565158), "speed: MB");
        eq("620 KB/s", Downloads.speed(635000), "speed: KB");
        eq("", Downloads.speed(0), "speed: none");
        eq(1, Downloads.gone(items, items.subList(1, 3)).size(), "gone: one left");

        // The calls.
        RadarrTest.Fake radarr = new RadarrTest.Fake();
        final List<String> qSeen = new CopyOnWriteArrayList<>(), qBodies = new CopyOnWriteArrayList<>(), qHeaders = new CopyOnWriteArrayList<>();
        final String[] info = {"[{\"hash\":\"" + A + "\",\"state\":\"downloading\",\"progress\":0.4,\"dlspeed\":2097152,\"eta\":600}]"};
        HttpServer qbit = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        qbit.createContext("/", ex -> {
            qSeen.add(ex.getRequestMethod() + " " + ex.getRequestURI());
            qHeaders.add(ex.getRequestHeaders().getFirst("Referer") + "/" + ex.getRequestHeaders().getFirst("Origin") + "/" + ex.getRequestHeaders().getFirst("X-Api-Key")
                + "/" + ex.getRequestHeaders().getFirst("Content-Type"));
            ByteArrayOutputStream in = new ByteArrayOutputStream();
            try (InputStream is = ex.getRequestBody()) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = is.read(buf)) > 0) in.write(buf, 0, n);
            }
            qBodies.add(new String(in.toByteArray(), StandardCharsets.UTF_8));
            boolean get = ex.getRequestMethod().equals("GET");
            byte[] out = (get ? info[0] : "").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(!get && !ex.getRequestMethod().equals("POST") ? 405 : 200, out.length == 0 ? -1 : out.length);
            if (out.length > 0) try (OutputStream os = ex.getResponseBody()) { os.write(out); }
            ex.close();
        });
        qbit.start();
        String q = "http://127.0.0.1:" + qbit.getAddress().getPort();

        radarr.route("GET /api/v3/queue", 200, queue(record(1, "downloading", "downloading", "ok", ",\"downloadId\":\"" + A + "\"")));
        Radarr.Result r = Radarr.queue(radarr.base(), "k", q + "/", new ArrayList<Downloads.Item>());
        eq(Radarr.OK, r.state, "queue: state");
        eq(1, r.items.size(), "queue: one item");
        eq(2097152L, r.items.get(0).speed, "queue: qBittorrent's speed");
        eq(40, r.items.get(0).percent(), "queue: qBittorrent's progress");
        eq("GET /api/v2/torrents/info?hashes=" + A, qSeen.get(0), "queue: asks qBittorrent by hash");
        eq("GET /api/v3/queue?includeMovie=true&pageSize=50", radarr.seen.get(0), "queue: request");
        List<Downloads.Item> before = r.items;

        // qBittorrent off: Radarr's queue alone.
        info[0] = "not json";
        r = Radarr.queue(radarr.base(), "k", q, before);
        eq(Radarr.OK, r.state, "queue: qBittorrent's bad answer is not a failure");
        eq(-1L, r.items.get(0).speed, "queue: no speed without qBittorrent");
        r = Radarr.queue(radarr.base(), "k", "", before);
        eq(25, r.items.get(0).percent(), "queue: no qBittorrent set, Radarr's progress");

        // It left the queue and Radarr has the file: ready. Without the file (removed by hand): not.
        radarr.route("GET /api/v3/queue", 200, queue());
        radarr.route("GET /api/v3/movie", 200, "[{\"id\":5,\"hasFile\":true}]");
        radarr.route("GET /api/v3/history/movie", 200, "[{\"downloadId\":\"" + A.toUpperCase() + "\"}]");
        radarr.seen.clear();
        r = Radarr.queue(radarr.base(), "k", q, before);
        eq(0, r.items.size(), "ready: queue empty");
        eq(1, r.ready.size(), "ready: one");
        eq("GET /api/v3/movie?tmdbId=77", radarr.seen.get(1), "ready: asks for the movie");
        eq("GET /api/v3/history/movie?movieId=5&eventType=3", radarr.seen.get(2), "ready: asks for the movie's imports");
        radarr.route("GET /api/v3/history/movie", 200, "[{\"downloadId\":\"OLDERFILE\"}]");
        eq(0, Radarr.queue(radarr.base(), "k", q, before).ready.size(), "ready: cancelled, an older file only: not ready");
        radarr.route("GET /api/v3/movie", 200, "[{\"id\":5,\"hasFile\":false}]");
        eq(0, Radarr.queue(radarr.base(), "k", q, before).ready.size(), "ready: no file, not ready");
        eq(true, Radarr.library(radarr.base(), "k", 77).state == Radarr.OK && !Radarr.library(radarr.base(), "k", 77).hasFile, "library: no file");
        eq(Radarr.UNAUTHORIZED, Radarr.queue(radarr.base(), "wrong", q, before).state, "queue: wrong key");
        radarr.route("GET /api/v3/queue", 200, "[]");
        eq(Radarr.BAD_ANSWER, Radarr.queue(radarr.base(), "k", q, before).state, "queue: bad answer");

        // Pause, resume, start now.
        qSeen.clear();
        qBodies.clear();
        qHeaders.clear();
        eq(Radarr.OK, Radarr.torrent(q, A, Radarr.STOP).state, "stop: state");
        eq(Radarr.OK, Radarr.torrent(q, A, Radarr.START).state, "start: state");
        eq(Radarr.OK, Radarr.torrent(q, A, Radarr.FORCE).state, "force: state");
        eq("[POST /api/v2/torrents/stop, POST /api/v2/torrents/start, POST /api/v2/torrents/setForceStart]", qSeen.toString(), "torrent: requests");
        eq("[hashes=" + A + ", hashes=" + A + ", hashes=" + A + "&value=true]", qBodies.toString(), "torrent: bodies");
        eq("null/null/null/application/x-www-form-urlencoded", qHeaders.get(0), "torrent: no Referer, Origin or key; a form");
        eq(Radarr.ERROR, Radarr.torrent(q, "not-a-hash&x=1", Radarr.STOP).state, "torrent: a bad hash is never sent");
        eq(3, qSeen.size(), "torrent: nothing sent for it");

        // Remove.
        Downloads.Item item = before.get(0);
        radarr.route("DELETE /api/v3/queue/1", 200, "{}");
        radarr.seen.clear();
        qSeen.clear();
        eq(Radarr.OK, Radarr.remove(radarr.base(), "k", q, item, true).state, "remove with data: state");
        eq("[DELETE /api/v3/queue/1?removeFromClient=true&blocklist=false]", radarr.seen.toString(), "remove with data: request");
        eq(0, qSeen.size(), "remove with data: qBittorrent is left to Radarr");
        radarr.seen.clear();
        eq(Radarr.OK, Radarr.remove(radarr.base(), "k", q, item, false).state, "remove, keep data: state");
        eq("[DELETE /api/v3/queue/1?removeFromClient=false&blocklist=false]", radarr.seen.toString(), "remove, keep data: request");
        eq("[POST /api/v2/torrents/stop]", qSeen.toString(), "remove, keep data: stopped first");
        radarr.route("DELETE /api/v3/queue/1", 404, "{\"message\":\"NotFound\"}");
        r = Radarr.remove(radarr.base(), "k", q, item, true);
        eq(Radarr.ERROR, r.state, "remove: gone already");
        eq("NotFound", r.message, "remove: Radarr's message");

        // Jellyfin: the item with the movie's TMDB id.
        String found = "{\"Items\":[{\"Name\":\"Other\",\"Id\":\"aaa\",\"ProviderIds\":{\"Tmdb\":\"78\"}},{\"Name\":\"No ids\",\"Id\":\"ccc\"},"
            + "{\"Name\":\"Some Movie\",\"Id\":\"bbb\",\"ProviderIds\":{\"Imdb\":\"tt1\",\"Tmdb\":\"77\"}}],\"TotalRecordCount\":3}";
        eq("bbb", Releases.jellyfinId(found, 77, null, null), "jellyfin: by TMDB id");
        eq(null, Releases.jellyfinId(found, 79, null, null), "jellyfin: not there");
        String imdbOnly = "{\"Items\":[{\"Name\":\"Hope\",\"Id\":\"a6e2\",\"ProviderIds\":{\"Imdb\":\"tt27369017\"}}]}";
        eq("a6e2", Releases.jellyfinId(imdbOnly, 1, "tt27369017", "Other name"), "jellyfin: only an IMDb id");
        eq("a6e2", Releases.jellyfinId(imdbOnly, 1, null, "hope"), "jellyfin: no ids that match, the one named so");
        eq(null, Releases.jellyfinId(imdbOnly, 1, "tt2", "Hopeful"), "jellyfin: nothing matches");
        String twoNamed = "{\"Items\":[{\"Name\":\"Hope\",\"Id\":\"x\"},{\"Name\":\"Hope\",\"Id\":\"y\"}]}";
        eq(null, Releases.jellyfinId(twoNamed, 1, null, "Hope"), "jellyfin: two named so, neither");
        final List<String> jSeen = new CopyOnWriteArrayList<>();
        HttpServer jelly = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        jelly.createContext("/", ex -> {
            jSeen.add(ex.getRequestURI() + " " + ex.getRequestHeaders().getFirst("Authorization"));
            boolean ok = "MediaBrowser Token=\"jk\"".equals(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] out = found.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(ok ? 200 : 401, ok ? out.length : -1);
            if (ok) try (OutputStream os = ex.getResponseBody()) { os.write(out); }
            ex.close();
        });
        jelly.start();
        String j = "http://127.0.0.1:" + jelly.getAddress().getPort();
        eq("bbb", Radarr.jellyfinItem(j, "jk", 77, null, "Some Movie & More", 2019), "jellyfin: found");
        eq("/Items?recursive=true&includeItemTypes=Movie&fields=ProviderIds&limit=50&searchTerm=Some+Movie+%26+More&years=2018,2019,2020 MediaBrowser Token=\"jk\"",
            jSeen.get(0), "jellyfin: request");
        eq(null, Radarr.jellyfinItem(j, "wrong", 77, null, "Some Movie", 2019), "jellyfin: key refused");
        eq(null, Radarr.jellyfinItem("http://127.0.0.1:1", "jk", 77, null, "Some Movie", 2019), "jellyfin: unreachable");
        jelly.stop(0);

        radarr.server.stop(0);
        qbit.stop(0);
        if (failures > 0) {
            System.out.println(failures + " failed");
            System.exit(1);
        }
        System.out.println("DownloadsTest: ok");
    }
}
