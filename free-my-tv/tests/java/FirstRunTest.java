package io.freemytv;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a TV nobody set up starts from: when the setup shows, the time zones, the languages' tabs, versions. */
public final class FirstRunTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static List<String> l(String csv) { return Arrays.asList(csv.split(",")); }

    public static void main(String[] args) throws Exception {
        setup();
        zones();
        languages();
        tabsInView();
        versions();
        System.out.println("FirstRunTest: ok");
    }

    private static void setup() {
        eq(true, FirstRun.pending(null, false, false, false), "nothing on the TV: the setup");
        eq(false, FirstRun.pending(null, true, false, false), "an update, settings saved");
        eq(false, FirstRun.pending(null, false, true, false), "an update, the switch was made");
        eq(false, FirstRun.pending(null, false, false, true), "a build with its TMDB key");
        eq(true, FirstRun.pending(FirstRun.OPEN, true, true, false), "left half way: its own settings don't end it");
        eq(false, FirstRun.pending(FirstRun.OPEN, true, false, true), "left after connecting TMDB");
        eq(false, FirstRun.pending(FirstRun.DONE, false, false, false), "shown once");
    }

    private static void zones() throws Exception {
        eq("[BR, -23.53, -46.62, São Paulo]", Arrays.toString(Zones.find("America/Sao_Paulo")), "a zone");
        eq("Kolkata", Zones.find("Asia/Calcutta")[3], "an old name");
        eq(null, Zones.find("GMT+02:00"), "not a place");
        eq(null, Zones.find("Asia"), "part of a name");
        eq(null, Zones.find(""), "no name");
        // The same table as the web app's
        String js = new String(Files.readAllBytes(Paths.get("web/zones.js")), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("\"([^\"]+)\":\"([^\"=]+)\"").matcher(js);
        int n = 0;
        while (m.find()) {
            String[] p = m.group(2).split(","), z = Zones.find(m.group(1));
            eq(p[0] + p[1] + p[2], z[0] + z[1] + z[2], m.group(1));
            n++;
        }
        eq(true, n > 300, "zones compared");
    }

    private static void languages() {
        List<String> none = new ArrayList<>(), six = l("ta,en,ml,te,hi,kn");
        eq("ta", Languages.tab("ta"), "Tamil's tab keeps its id");
        eq("en-movie", Languages.tab("en"), "English's too");
        eq("lang-ml", Languages.tab("ml"), "never \"ml\": that id became Pan-India");
        eq(l("pt,en"), Languages.guess("pt", "pt"), "the TV's language and English");
        eq(l("en"), Languages.guess("en", "en"), "English once");
        eq(l("de,no,en"), Languages.guess("de", "nb"), "TMDB's code for Norwegian");
        eq(l("en"), Languages.guess("xx", ""), "an unknown language");
        eq(8, Languages.parse(String.join(",", Languages.codes())).size(), "at most 8");
        eq(l("ko,ta"), Languages.parse(" KO, ta,ko,zz,"), "cleaned up");

        eq("trending,pt,mylist", Languages.tabs("trending,pt,mylist", six, six), "nothing changed");
        eq("trending,lang-hi,en-movie,other,mylist", Languages.tabs("trending,other,mylist", none, l("hi,en")), "a new TV");
        String was = "trending,ta,en-movie,pan,other,mylist";
        eq("trending,ta,en-movie,lang-ko,pan,other,mylist", Languages.tabs(was, six, l("ta,en,ml,te,hi,kn,ko")), "one more: only its tab is new");
        eq("trending,en-movie,pan,other,mylist", Languages.tabs(was, six, l("en,ml,te,hi,kn")), "one less");
        eq(was, Languages.tabs(was, l("ta,en,te,kn"), l("ta,en,te,kn,hi")), "Pan-India shows it already");
        eq("trending,ta,en-movie,lang-hi,other", Languages.tabs("trending,ta,en-movie,other", l("ta,en"), l("ta,en,hi")), "no Pan-India tab: its own");
        eq("other,en-movie,trending,ta", Languages.tabs("other,ta,trending,en-movie", l("ta,en"), l("en,ta")), "another order: the others stay");
        eq("other,en-movie,ta", Languages.tabs("other,en-movie,ta", six, l("ta,en,ml,te,hi")), "an order of your own survives another change");
        eq("mylist", Languages.tabs("mylist", six, l("en,ta,ml,te,hi,kn")), "tabs you turned off stay off");
        eq("lang-fr,mylist", Languages.tabs("mylist", Collections.singletonList("en"), l("en,fr")), "no other tab to follow");
    }

    private static void tabsInView() {
        float[] w = {10, 10, 10, 10, 10, 10};   // 20 each with the padding, 2 between
        eq(0, Rows.firstTab(w, 6, 5, 3, 0, 10, 2, 130), "all fit");
        eq(0, Rows.firstTab(w, 6, 2, 0, 0, 10, 2, 70), "in view: stays");
        eq(1, Rows.firstTab(w, 6, 3, 0, 0, 10, 2, 70), "one to the right");
        eq(1, Rows.firstTab(w, 6, 2, 1, 0, 10, 2, 70), "back inside the view: stays");
        eq(0, Rows.firstTab(w, 6, 0, 3, 0, 10, 2, 70), "back to the first");
        eq(5, Rows.firstTab(w, 6, 5, 0, 0, 10, 2, 5), "a name wider than the room");
        eq(2, Rows.firstTab(w, 6, 3, 0, 20, 10, 2, 70), "its arrow counts");
    }

    private static void versions() {
        for (String[] v : new String[][] {{"v1.2", "1.1"}, {"1.10", "1.9"}, {"v2", "1.9.9"}, {"1.1.1", "1.1"}, {"v1.2", "1.2-beta"}, {"v1.2-rc1", "1.1"}}) {
            eq(true, Version.newer(v[0], v[1]), v[0] + " over " + v[1]);
            eq(false, Version.newer(v[1], v[0]), v[1] + " over " + v[0]);
        }
        for (String v : new String[] {"1.1", "v1.1", "1.1.0", "1.1-rc2", "", "latest", "99999999999", "2.x", "1.2.3.4.5"}) eq(false, Version.newer(v, "1.1"), v + " over 1.1");
        eq(false, Version.newer("v2", ""), "installed unknown");
        eq("1.2", Version.plain("v1.2"), "as the app says it");

        List<Inbox.Note> notes = Inbox.add(Inbox.add(new ArrayList<>(), Inbox.OUT, "movie:1", "M", 1), Inbox.UPDATE, "update:1.2", "Free My TV 1.2", 2);
        notes = Inbox.parse(Inbox.write(notes), 3);
        eq(2, notes.size(), "kept in the bell");
        eq(2, Inbox.withoutOldUpdates(notes, "1.1").size(), "still newer");
        eq(1, Inbox.withoutOldUpdates(notes, "1.2").size(), "installed: gone");
    }
}
