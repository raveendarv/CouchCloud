package io.freemytv;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Run by tools/test.sh: Jellyfin's client against a fake Jellyfin on 127.0.0.1. */
public class JellyfinTest {
    private static int failures;

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    private interface Call { Object run() throws IOException; }

    private static void fails(int state, Call c, String what) {
        try {
            c.run();
            eq(state, "no failure", what);
        } catch (Jellyfin.Failure e) {
            eq(state, e.state, what);
            eq(false, e.getMessage().contains("127.0.0.1") || e.getMessage().contains("secret"), what + ": says no address or key");
        } catch (IOException e) {
            eq(state, e, what);
        }
    }

    public static void main(String[] args) throws Exception {
        final Map<String, String> routes = new HashMap<>();
        final List<String> seen = new CopyOnWriteArrayList<>(), sent = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", ex -> {
            seen.add(ex.getRequestURI().toString());
            // As Jellyfin 12 with its defaults: this header alone counts.
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            boolean ok = "MediaBrowser Token=\"secret\"".equals(auth)
                || (auth != null && auth.equals("MediaBrowser Client=\"Free My TV\", Device=\"TV\", DeviceId=\"tv-1\", Version=\"1.1\"") && ex.getRequestURI().getPath().contains("QuickConnect"));
            sent.add(ex.getRequestMethod() + " " + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String body = routes.get(ex.getRequestURI().getPath());
            byte[] out = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(!ok ? 401 : body == null ? 404 : 200, ok && out.length > 0 ? out.length : -1);
            if (ok && out.length > 0) try (OutputStream os = ex.getResponseBody()) { os.write(out); }
            ex.close();
        });
        server.start();
        final String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";

        // Signing in with a code
        routes.put("/QuickConnect/Initiate", "{\"Authenticated\":false,\"Secret\":\"s&1\",\"Code\":\"123456\"}");
        Jellyfin.Code code = Jellyfin.begin(base, "tv-1", "1.1");
        eq("123456 POST ", code.code + " " + sent.get(0), "sign-in: a code");
        routes.put("/QuickConnect/Connect", "{\"Authenticated\":false}");
        eq(null, Jellyfin.finish(base, "tv-1", "1.1", code), "sign-in: not approved yet");
        eq("/QuickConnect/Connect?secret=s%261", seen.get(1), "sign-in: asked with the secret");
        eq(2, seen.size(), "sign-in: no token is asked for before");
        routes.put("/QuickConnect/Connect", "{\"Authenticated\":true}");
        routes.put("/Users/AuthenticateWithQuickConnect", "{\"User\":{\"Id\":\"u1\",\"Name\":\"Ann\"},\"AccessToken\":\"secret\"}");
        eq("[secret, u1, Ann]", Arrays.toString(Jellyfin.finish(base, "tv-1", "1.1", code)), "sign-in: whoever approved it");
        eq("POST {\"Secret\":\"s&1\"}", sent.get(3), "sign-in: the secret for the token");
        routes.put("/Users/AuthenticateWithQuickConnect", "{\"AccessToken\":\"secret\"}");
        fails(Jellyfin.BAD_ANSWER, () -> Jellyfin.finish(base, "tv-1", "1.1", code), "sign-in: nobody in the answer");
        routes.remove("/QuickConnect/Connect");
        fails(Jellyfin.ERROR, () -> Jellyfin.finish(base, "tv-1", "1.1", code), "sign-in: the code ran out");
        fails(Jellyfin.UNAUTHORIZED, () -> Jellyfin.begin(base, "another", "1.1"), "sign-in: Quick Connect is off");
        routes.put("/QuickConnect/Initiate", "{}");
        fails(Jellyfin.BAD_ANSWER, () -> Jellyfin.begin(base, "tv-1", "1.1"), "sign-in: no code");
        routes.put("/Sessions/Logout", "{}");
        Jellyfin.signOut(base, "secret");
        eq("/Sessions/Logout", seen.get(seen.size() - 1), "sign-out");

        // Recently added
        routes.put("/Items", "{\"Items\":["
            + "{\"Name\":\"A Film\",\"Id\":\"f1\",\"Type\":\"Movie\",\"ProductionYear\":2024,\"RunTimeTicks\":72000000000,\"ProviderIds\":{\"Tmdb\":\"603\"},\"ImageTags\":{\"Primary\":\"p1\"},\"BackdropImageTags\":[\"b1\",\"b2\"]},"
            + "{\"Name\":\"Birthday\",\"Id\":\"v1\",\"Type\":\"Video\",\"ImageTags\":{\"Primary\":\"p2\"},\"BackdropImageTags\":[]},"
            + "{\"Name\":\"A Course\",\"Id\":\"s1\",\"Type\":\"Series\",\"ProviderIds\":{\"Tmdb\":\"oops\"},\"ImageTags\":{\"Primary\":\"../../etc\"}},"
            + "{\"Name\":\"No id\",\"Type\":\"Movie\"}],\"TotalRecordCount\":0}");
        seen.clear();
        List<Jellyfin.Item> items = Jellyfin.recent(base, "secret", "u1", 40);
        eq("/Items?userId=u1&recursive=true&includeItemTypes=Movie,Series&collapseBoxSetItems=false&sortBy=DateCreated&sortOrder=Descending"
            + "&enableUserData=false&limit=40&enableTotalRecordCount=false&imageTypeLimit=1&enableImageTypes=Primary,Backdrop,Thumb&fields=ProviderIds", seen.get(0), "recent: request");
        eq(3, items.size(), "recent: the one without an id is left out");
        Jellyfin.Item film = items.get(0), video = items.get(1), course = items.get(2);
        eq("f1 603 2024 7200000 /jf-f1-Primary-p1 /jf-f1-Backdrop-b1", film.id + " " + film.tmdb + " " + film.year + " " + film.duration + " " + film.poster + " " + film.wide, "recent: a film");
        eq("0 null /jf-v1-Primary-p2", video.tmdb + " " + video.poster + " " + video.wide, "recent: a home video shows its frame");
        eq("0 null " + Jellyfin.NO_IMAGE, course.tmdb + " " + course.poster + " " + course.wide, "recent: no TMDB number, and a tag that can't be a file's name");

        // Half watched
        routes.put("/UserItems/Resume", "{\"Items\":[{\"Name\":\"Pilot\",\"Id\":\"e1\",\"Type\":\"Episode\",\"SeriesName\":\"A Show\",\"SeriesId\":\"s2\",\"ParentIndexNumber\":1,\"IndexNumber\":2,"
            + "\"RunTimeTicks\":36000000000,\"ParentBackdropItemId\":\"s2\",\"ParentBackdropImageTags\":[\"b9\"],\"ImageTags\":{\"Primary\":\"p9\"},"
            + "\"UserData\":{\"PlaybackPositionTicks\":6000000000,\"LastPlayedDate\":\"2026-12-20T10:11:12.1234567Z\"}}]}");
        seen.clear();
        Jellyfin.Item ep = Jellyfin.resume(base, "secret", "u1", 12).get(0);
        eq(true, seen.get(0).startsWith("/UserItems/Resume?userId=u1&mediaTypes=Video&limit=12"), "resume: request");
        eq("A Show|Pilot|1|2|600000|3600000|/jf-s2-Backdrop-b9", ep.series + "|" + ep.name + "|" + ep.season + "|" + ep.episode + "|" + ep.position + "|" + ep.duration + "|" + ep.wide, "resume: an episode");
        eq(java.time.Instant.parse("2026-12-20T10:11:12.123Z").toEpochMilli(), ep.playedAt, "resume: when");
        routes.put("/UserItems/Resume", "{\"oops\":1}");
        fails(Jellyfin.BAD_ANSWER, () -> Jellyfin.resume(base, "secret", "u1", 12), "resume: another answer");
        routes.put("/UserItems/Resume", "<html>");
        fails(Jellyfin.BAD_ANSWER, () -> Jellyfin.resume(base, "secret", "u1", 12), "resume: not JSON");
        routes.remove("/UserItems/Resume");
        fails(Jellyfin.ERROR, () -> Jellyfin.resume(base, "secret", "u1", 12), "resume: too old a server");

        // The app's own media session against that list
        List<String> names = Arrays.asList("A Show", "Pilot", "A Film", null);
        eq(true, Jellyfin.knows("Whatever", 100, names, 100), "session: from before the list");
        eq(true, Jellyfin.knows("pilot", 200, names, 100), "session: newer, the same episode");
        eq(false, Jellyfin.knows("Another", 200, names, 100), "session: newer, another title");
        eq(false, Jellyfin.knows(null, 200, names, 100), "session: newer, nameless");

        // One title
        seen.clear();
        eq("f1", Jellyfin.find(base, "secret", "u1", "movie", 603, null, "A Film & More", 2024), "find: found");
        eq("/Items?userId=u1&recursive=true&includeItemTypes=Movie&fields=ProviderIds&limit=50&searchTerm=A+Film+%26+More&years=2023,2024,2025", seen.get(0), "find: request");
        Jellyfin.find(base, "secret", "u1", "tv", 603, null, "A Show", 0);
        eq("/Items?userId=u1&recursive=true&includeItemTypes=Series&fields=ProviderIds&limit=50&searchTerm=A+Show", seen.get(1), "find: a series");
        int asked = seen.size();
        eq(null, Jellyfin.find(base, "secret", "", "movie", 603, null, "A Film", 2024), "find: nobody chosen, nothing told");
        eq(asked, seen.size(), "find: nobody chosen, not even asked");
        eq(null, Jellyfin.find(base, "wrong", "u1", "movie", 603, null, "A Film", 2024), "find: key refused");
        eq(null, Jellyfin.find("http://127.0.0.1:1", "secret", "u1", "movie", 603, null, "A Film", 2024), "find: unreachable");

        // Pictures
        File dir = Files.createTempDirectory("jf").toFile(), to = new File(dir, "a.jpg");
        routes.put("/Items/f1/Images/Backdrop", "picture");
        seen.clear();
        Jellyfin.image(base, "secret", film.wide, 1280, to);
        eq("/Items/f1/Images/Backdrop?tag=b1&quality=90&maxWidth=1280", seen.get(0), "picture: request, without the key");
        eq("picture", new String(Files.readAllBytes(to.toPath()), StandardCharsets.UTF_8), "picture: saved");
        File none = new File(dir, "b.jpg");
        fails(Jellyfin.ERROR, () -> { Jellyfin.image(base, "secret", video.wide, 500, none); return null; }, "picture: gone");
        fails(Jellyfin.ERROR, () -> { Jellyfin.image(base, "secret", Jellyfin.NO_IMAGE, 500, none); return null; }, "picture: the item has none");
        eq("[a.jpg]", Arrays.toString(dir.list()), "picture: nothing half saved");

        // Off: the pictures don't each wait for it
        server.stop(0);
        fails(Jellyfin.UNREACHABLE, () -> Jellyfin.recent(base, "secret", "u1", 1), "off");
        ServerAgain again = new ServerAgain(server.getAddress().getPort());
        fails(Jellyfin.UNREACHABLE, () -> { Jellyfin.image(base, "secret", film.wide, 500, none); return null; }, "off: a picture isn't even asked for");
        eq(0, again.asked, "off: no request");
        Jellyfin.find(base, "secret", "u1", "movie", 1, null, "x", 0);   // it answers again
        try { Jellyfin.image(base, "secret", film.wide, 500, none); } catch (IOException ignored) { }
        eq(2, again.asked, "back: pictures are asked for again");
        again.server.stop(0);
        for (File f : dir.listFiles()) f.delete();
        dir.delete();

        if (failures > 0) {
            System.out.println(failures + " failed");
            System.exit(1);
        }
        System.out.println("JellyfinTest: ok");
        System.exit(0);
    }

    /** The same port, answering again. */
    private static final class ServerAgain {
        final HttpServer server;
        volatile int asked;

        ServerAgain(int port) throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
            server.createContext("/", ex -> {
                asked++;
                ex.sendResponseHeaders(404, -1);
                ex.close();
            });
            server.start();
        }
    }
}
