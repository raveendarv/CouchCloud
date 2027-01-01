package io.freemytv;

import java.util.ArrayList;
import java.util.List;

/** Run by tools/test.sh. */
public class ReleasesTest {
    private static int failures;

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    private static void throwsIae(String json, String what) {
        try {
            Releases.parse(json, 60);
            failures++;
            System.out.println("FAIL " + what + ": wanted IllegalArgumentException, got none");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    static final String SAMPLE = "[\n"
        + " {\"guid\":\"g-A\",\"indexerId\":3,\"title\":\"The.Matrix.1999.1080p.WEB-DL.DDP5.1.H.264-GRP\",\"size\":4509715660,\"seeders\":12,\"leechers\":3,\"protocol\":\"torrent\",\"indexer\":\"1337x\",\"ageHours\":80.5,\"quality\":{\"quality\":{\"id\":3,\"name\":\"WEBDL-1080p\"}},\"rejected\":false,\"rejections\":[],\"downloadAllowed\":true},\n"
        + " {\"guid\":\"magnet:?xt=urn:btih:ABC&dn=a\\\"b\",\"indexerId\":7,\"title\":\"The Matrix 1999 1080p BluRay x264\",\"size\":2254857830,\"seeders\":152,\"leechers\":20,\"protocol\":\"torrent\",\"indexer\":\"YTS\",\"ageHours\":30.2,\"quality\":{\"quality\":{\"name\":\"Bluray-1080p\"}},\"rejected\":true,\"rejections\":[\"Custom Formats score of 0 is below minimum\",\"Other\"],\"downloadAllowed\":true},\n"
        + " {\"guid\":\"g-C\",\"indexerId\":9,\"title\":\"The.Matrix.1999.720p.HDTV\",\"size\":770703360,\"protocol\":\"usenet\",\"indexer\":\"NZBgeek\",\"age\":400,\"quality\":{\"quality\":{\"name\":\"HDTV-720p\"}},\"rejected\":true,\"rejections\":[{\"reason\":\"Not an upgrade\",\"type\":\"permanent\"}]},\n"
        + " {\"guid\":\"g-D\",\"indexerId\":3,\"title\":\"Matrix\",\"size\":0,\"protocol\":\"torrent\",\"indexer\":\"1337x\",\"ageHours\":0.4,\"rejected\":false},\n"
        + " {\"guid\":\"g-E\",\"indexerId\":3,\"title\":\"Wrong movie\",\"size\":1,\"seeders\":999,\"protocol\":\"torrent\",\"downloadAllowed\":false},\n"
        + " {\"guid\":\"g-F\",\"indexerId\":3,\"title\":\"The Matrix 1999 2160p\",\"size\":1073741824,\"seeders\":12,\"leechers\":0,\"protocol\":\"torrent\",\"indexer\":\"1337x\",\"ageHours\":8760,\"quality\":{\"quality\":{\"name\":\"Bluray-2160p\"}},\"rejected\":false},\n"
        + " \"junk\",\n"
        + " {\"title\":\"no guid\"}\n"
        + "]";

    private static List<String> guids(List<Releases.Row> rows) {
        List<String> g = new ArrayList<>();
        for (Releases.Row r : rows) g.add(r.guid);
        return g;
    }

    private static Releases.Row row(List<Releases.Row> rows, String guid) {
        for (Releases.Row r : rows) if (r.guid.equals(guid)) return r;
        failures++;
        System.out.println("FAIL no row " + guid);
        return new Releases.Row();
    }

    private static Releases.Row oneAge(String hoursField) {
        return Releases.parse("[{\"guid\":\"x\"," + hoursField + "}]", 60).get(0);
    }

    private static void age(String hoursField, int n, char unit) {
        Releases.Row r = oneAge(hoursField);
        eq(n, r.ageN, "ageN of " + hoursField);
        eq(unit, r.ageUnit, "ageUnit of " + hoursField);
    }

    public static void main(String[] args) {
        eq(11, Releases.indexerId("[{\"id\":7,\"name\":\"YTS\"},{\"id\":11,\"name\":\"1TamilMV\",\"fields\":[{\"name\":\"x\"}]}]", "tamilmv"), "indexerId: by name");
        eq(-1, Releases.indexerId("[{\"id\":7,\"name\":\"YTS\"}]", "tamilmv"), "indexerId: none");
        List<Releases.Row> rows = Releases.parse(SAMPLE, 60);
        List<String> want = new ArrayList<>();
        want.add("magnet:?xt=urn:btih:ABC&dn=a\"b");
        want.add("g-A");
        want.add("g-F");
        want.add("g-D");
        want.add("g-C");
        eq(want, guids(rows), "order: seeders desc (stable), unknown seeders, then usenet; no g-E, junk, guid-less");
        eq(want.subList(0, 2), guids(Releases.parse(SAMPLE, 2)), "cut to max");

        String ties = "[{\"guid\":\"z-usenet\",\"protocol\":\"usenet\"},"
            + "{\"guid\":\"z-torrent\",\"protocol\":\"torrent\"},"
            + "{\"guid\":\"a-usenet\",\"protocol\":\"usenet\"},"
            + "{\"guid\":\"a-torrent\",\"protocol\":\"torrent\",\"seeders\":null}]";
        eq("[z-torrent, a-torrent, z-usenet, a-usenet]", guids(Releases.parse(ties, 60)).toString(),
            "unknown-seeder torrents and usenet ties keep Radarr's order");

        List<Releases.Row> indexers = Releases.parse("[{\"guid\":\"suffix\",\"size\":1932735283,"
            + "\"quality\":{\"quality\":{\"name\":\"WEBRip-1080p\"}},\"indexer\":\"The Pirate Bay (Prowlarr)\"},"
            + "{\"guid\":\"name\",\"indexer\":\"Prowlarr\"},"
            + "{\"guid\":\"middle\",\"indexer\":\"X (Prowlarr) Y\"}]", 60);
        eq("The Pirate Bay", row(indexers, "suffix").indexer, "strip Prowlarr suffix from the indexer");
        eq("1.8 GB", row(indexers, "suffix").size, "suffix size");
        eq("Prowlarr", row(indexers, "name").indexer, "Prowlarr is a standalone name");
        eq("X (Prowlarr) Y", row(indexers, "middle").indexer, "keep Prowlarr in the middle of an indexer name");

        Releases.Row a = row(rows, "g-A");
        eq(12, a.seeders, "g-A seeders");
        eq(3, a.indexerId, "g-A indexerId");
        eq(false, a.rejected, "g-A rejected");
        eq("", a.reason, "g-A reason");
        eq("4.2 GB", a.size, "g-A size");
        eq("1337x", a.indexer, "g-A indexer");
        eq(3, a.ageN, "g-A ageN");
        eq('d', a.ageUnit, "g-A ageUnit");

        Releases.Row m = row(rows, "magnet:?xt=urn:btih:ABC&dn=a\"b");
        eq(true, m.rejected, "magnet rejected");
        eq("Custom Formats score of 0 is below minimum", m.reason, "magnet reason");
        eq("2.1 GB", m.size, "magnet size");
        eq("YTS", m.indexer, "magnet indexer");
        eq(30, m.ageN, "magnet ageN");
        eq('h', m.ageUnit, "magnet ageUnit");

        Releases.Row c = row(rows, "g-C");
        eq(-1, c.seeders, "g-C seeders");
        eq("Not an upgrade", c.reason, "g-C reason (object with reason)");
        eq("735 MB", c.size, "g-C size");
        eq("NZBgeek", c.indexer, "g-C indexer");
        eq(1, c.ageN, "g-C ageN");
        eq('y', c.ageUnit, "g-C ageUnit (age in days)");
        eq("usenet", c.protocol, "g-C protocol");

        Releases.Row d = row(rows, "g-D");
        eq(-1, d.seeders, "g-D seeders");
        eq("", d.size, "g-D size");
        eq("1337x", d.indexer, "g-D indexer");
        eq(1, d.ageN, "g-D ageN");
        eq('h', d.ageUnit, "g-D ageUnit");
        Releases.Row f = row(rows, "g-F");
        eq("1.0 GB", f.size, "g-F size");
        eq("1337x", f.indexer, "g-F indexer");
        eq(1, f.ageN, "g-F ageN");
        eq('y', f.ageUnit, "g-F ageUnit");

        age("\"ageHours\":47.9", 47, 'h');
        age("\"ageHours\":48", 2, 'd');
        age("\"ageHours\":8759", 364, 'd');
        age("\"ageHours\":8760", 1, 'y');
        age("\"age\":2", 2, 'd');
        age("\"ageHours\":1,\"age\":99", 1, 'h');
        eq(0, (int) oneAge("\"title\":\"t\"").ageUnit, "no age: unknown");
        eq(0, (int) Releases.parse("[{\"guid\":\"x\",\"ageHours\":null}]", 60).get(0).ageUnit, "null age: unknown");
        eq("message", Releases.parse("[{\"guid\":\"x\",\"rejected\":true,\"rejections\":[{\"message\":\"message\"}]}]", 60).get(0).reason, "rejection object with message");

        eq("4.2 GB", Releases.size(4509715660L), "size 4.2 GB");
        eq("1.0 GB", Releases.size(1073741824L), "size 1.0 GB");
        eq("1024 MB", Releases.size(1073741823L), "size just under 1 GB");
        eq("735 MB", Releases.size(770703360L), "size 735 MB");
        eq("", Releases.size(0), "size 0");

        eq(0, Releases.parse("[]", 60).size(), "empty array");
        throwsIae("{\"message\":\"x\"}", "an object is no release list");
        throwsIae("<html>", "html");
        throwsIae("", "empty text");
        throwsIae("[1,", "cut off");
        throwsIae("[] x", "trailing text");
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 100000; i++) deep.append('[');
        throwsIae(deep.toString(), "nesting too deep must not overflow the stack");

        eq(null, Releases.movie("[]"), "movie: none");
        eq(true, Releases.imported("[{\"eventType\":\"downloadFolderImported\",\"downloadId\":\"7DA52D54AB\"}]", "7da52d54ab"), "imported: this download");
        eq(false, Releases.imported("[{\"eventType\":\"downloadFolderImported\",\"downloadId\":\"458380E2\"}]", "7da52d54ab"), "imported: an older file only");
        eq(false, Releases.imported("[]", "7da52d54ab"), "imported: nothing");
        eq("[42, 1]", java.util.Arrays.toString(Releases.movie("[{\"id\":42,\"hasFile\":true,\"title\":\"x\"}]")), "movie with file");
        eq("[42, 0]", java.util.Arrays.toString(Releases.movie("[{\"id\":42}]")), "movie without file");
        eq(43, Releases.addedId("{\"id\":43,\"title\":\"x\"}"), "addedId");

        eq("D:\\Movies", Releases.firstPath("[{\"id\":1,\"path\":\"D:\\\\Movies\"},{\"path\":\"E:\\\\\"}]"), "firstPath");
        eq(null, Releases.firstPath("[]"), "firstPath none");
        eq(4, Releases.firstId("[{\"id\":4,\"name\":\"Any\"},{\"id\":6}]"), "firstId");
        eq(-1, Releases.firstId("[]"), "firstId none");

        eq("Couldn't find requested release in cache, try searching again",
            Releases.error("{\"message\":\"Couldn't find requested release in cache, try searching again\",\"description\":\"d\"}"), "error object");
        eq("This movie has already been added",
            Releases.error("[{\"propertyName\":\"TmdbId\",\"errorMessage\":\"This movie has already been added\"}]"), "error array");
        eq(null, Releases.error(""), "error empty");
        eq(null, Releases.error("<html>"), "error html");
        eq(null, Releases.error("{}"), "error {}");
        eq(null, Releases.error(null), "error null");

        eq("{\"title\":\"The \\\"Matrix\\\"\",\"year\":1999,\"tmdbId\":603,\"titleSlug\":\"603\",\"qualityProfileId\":4,\"rootFolderPath\":\"D:\\\\Movies\",\"monitored\":false,\"minimumAvailability\":\"released\",\"addOptions\":{\"searchForMovie\":false}}",
            Releases.addMovieBody("The \"Matrix\"", 1999, 603, 4, "D:\\Movies"), "addMovieBody");
        eq("{\"guid\":\"magnet:?xt=urn:btih:ABC&dn=a\\\"b\",\"indexerId\":7}", Releases.grabBody("magnet:?xt=urn:btih:ABC&dn=a\"b", 7), "grabBody");
        eq("{\"guid\":\"a\\u0001\\u001fb\",\"indexerId\":1}", Releases.grabBody("a\u0001\u001fb", 1), "control characters are escaped");
        eq("é", Releases.parse("[{\"guid\":\"\\u00e9\"}]", 60).get(0).guid, "\\u00e9 reads as é");
        eq("a\"b\\c/d\b\f\n\r\te", Releases.parse("[{\"guid\":\"a\\\"b\\\\c\\/d\\b\\f\\n\\r\\te\"}]", 60).get(0).guid, "every escape");

        // The feed: a film's posts read as one, newest film first; other indexers and names without a year are left out.
        List<Releases.Post> feed = Releases.latest(Releases.parse("["
            + "{\"guid\":\"1\",\"downloadAllowed\":false,\"indexer\":\"1TamilMV (Prowlarr)\",\"ageHours\":96.3,\"title\":\"Aazhi (2026) Tamil HQ HDRip - 720p - x264 - AAC - 1.2GB - ESub.mkv\"},"
            + "{\"guid\":\"2\",\"indexer\":\"1TamilMV (Prowlarr)\",\"ageHours\":96.2,\"title\":\"Aazhi (2026) Tamil TRUE WEB-DL - 1080p - AVC - AAC - 2.2GB - ESub.mkv\"},"
            + "{\"guid\":\"3\",\"indexer\":\"1TamilMV (Prowlarr)\",\"ageHours\":42,\"title\":\"King (Part 2) (2026) Telugu HQ PreDVD - 720p - x264 - 1.4GB.mkv\"},"
            + "{\"guid\":\"4\",\"indexer\":\"1TamilMV (Prowlarr)\",\"ageHours\":43,\"title\":\"King (Part 2) (2026) Tamil HQ PreDVD - 1080p - x264 - 2.8GB.mkv\"},"
            + "{\"guid\":\"5\",\"indexer\":\"YTS (Prowlarr)\",\"ageHours\":1,\"title\":\"Other (2026) 1080p\"},"
            + "{\"guid\":\"6\",\"indexer\":\"1TamilMV (Prowlarr)\",\"ageHours\":1,\"title\":\"No year here 1080p\"}]", 1000, true), "tamilmv");
        eq(2, feed.size(), "feed: two films");
        eq("King (Part 2)|2026|CAM|[Telugu, Tamil]|[1080p, 720p]|42.0", feed.get(0).name + "|" + feed.get(0).year + "|" + feed.get(0).source + "|" + feed.get(0).languages + "|" + feed.get(0).resolutions + "|" + feed.get(0).hours, "feed: newest film, its posts together");
        eq("Aazhi|WEB-DL|96.2", feed.get(1).name + "|" + feed.get(1).source + "|" + feed.get(1).hours, "feed: the best copy and the newest post");

        // YTS's own list: its order, the copies of a film together, no film without an IMDb id, an empty page past the end.
        List<Releases.Post> yts = Releases.yts("{\"status\":\"ok\",\"data\":{\"movie_count\":3,\"movies\":["
            + "{\"imdb_code\":\"tt38773219\",\"title\":\"Ebenezer\",\"year\":2026,\"language\":\"en\",\"date_uploaded_unix\":3600,\"torrents\":[{\"quality\":\"720p\",\"type\":\"web\"},{\"quality\":\"2160p\",\"type\":\"web\"},{\"quality\":\"1080p\",\"type\":\"web\"}]},"
            + "{\"imdb_code\":\"\",\"title\":\"No id\",\"year\":2026},"
            + "{\"imdb_code\":\"tt0058216\",\"title\":\"Hysteria\",\"year\":1965,\"torrents\":[{\"quality\":\"1080p\",\"type\":\"bluray\"}]}]}}", 2 * 3_600_000L);
        eq(2, yts.size(), "yts: two films");
        eq("sort_by=date_added", Releases.ytsQuery(false, "", 0), "yts: as it added them");
        eq("sort_by=download_count&query_term=2026", Releases.ytsQuery(true, "", 1798675200000L), "yts: the year's most downloaded (31 Dec 2026)");
        eq("sort_by=download_count&query_term=2026", Releases.ytsQuery(true, "", 1801353600000L), "yts: January still asks the last year (31 Jan 2027)");
        eq("sort_by=download_count&query_term=2027", Releases.ytsQuery(true, "", 1804032000000L), "yts: March asks its own (3 Mar 2027)");
        eq("sort_by=date_added&quality=2160p", Releases.ytsQuery(false, "4K", 0), "yts: only its 4K films");
        eq("sort_by=download_count&query_term=2026&quality=1080p", Releases.ytsQuery(true, "1080p", 1798675200000L), "yts: the most downloaded with a 1080p copy");
        eq("tt38773219|Ebenezer|2026|[en]|WEB-DL|[4K, 1080p, 720p]|1.0", yts.get(0).imdb + "|" + yts.get(0).name + "|" + yts.get(0).year + "|" + yts.get(0).languages + "|" + yts.get(0).source + "|" + yts.get(0).resolutions + "|" + yts.get(0).hours, "yts: a film, its copies together");
        eq("Hysteria|BluRay|BluRay|-1.0", yts.get(1).name + "|" + yts.get(1).source + "|" + Releases.grade(yts.get(1).source) + "|" + yts.get(1).hours, "yts: a disc copy, no date");
        eq(0, Releases.yts("{\"status\":\"ok\",\"data\":{\"movie_count\":3,\"page_number\":9}}", 0).size(), "yts: past the last page");
        List<Releases.Post> trend = Releases.yts("{\"data\":{\"movies\":[{\"imdb_code\":\"tt1\",\"title\":\"Old\",\"date_uploaded_unix\":3600},"
            + "{\"imdb_code\":\"tt2\",\"title\":\"New\",\"date_uploaded_unix\":864000},{\"imdb_code\":\"tt3\",\"title\":\"No date\"}]}}", 31 * 86_400_000L);
        Releases.ytsTrending(trend);
        eq("New", trend.size() == 1 ? trend.get(0).name : "" + trend.size(), "yts: trending keeps only what it added in the last 30 days");
        boolean refused = false;
        try {
            Releases.yts("<html>blocked</html>", 0);
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        eq(true, refused, "yts: a page that isn't its answer");

        if (failures > 0) {
            System.out.println(failures + " failed");
            System.exit(1);
        }
        System.out.println("ReleasesTest: ok");
    }
}
