package io.freemytv;

import java.io.File;
import java.util.Arrays;
import java.util.List;

/** tools/test.sh runs this: the profiles, where each one's things are, and the PIN. */
final class HouseholdTest {
    static void eq(Object got, Object want, String what) {
        if (!String.valueOf(got).equals(String.valueOf(want))) throw new AssertionError(what + ": " + got + ", not " + want);
    }

    /** What the app kept before there were profiles (Backup.FILES then). */
    private static final String[] BEFORE = {
            "files/recs/tmdb-token", "files/recs/profile.json", "files/recs/outbox.json", "files/recs/feedback.json",
            "files/recs/account.json", "files/recs/shown.json", "files/recs/episodes.txt", "files/recs/new-episodes.txt",
            "files/recs/simkl-token.json", "files/recs/simkl-sync.json", "files/recs/simkl-films.txt", "files/home-state.json", "files/remote-keys.txt", "files/keys.properties",
            "files/watching/sessions.json", "files/watching/stremio.json", "files/watching/jellyfin.json", "files/watching/hidden.json",
            "files/watching/launched.json", "files/watching/played.json", "files/watching/stremio-series.json", "shared_prefs/settings.xml", "shared_prefs/home-ui.xml",
    };

    public static void main(String[] a) {
        oneProfile();
        others();
        rules();
        pin();
        System.out.println("HouseholdTest: passed");
    }

    private static void oneProfile() {
        File files = new File("/data/user/0/io.freemytv/files");
        Household h = new Household();   // no people.json: a TV before profiles, or with one
        eq(h.now().id, Household.FIRST, "the one there is");
        eq(Household.dir(files, h.now().id), files, "its folder is getFilesDir()");
        for (String name : Household.OWN_PREFS) eq(Household.prefs(name, h.now().id), name, "its settings keep their name");
        eq(h.paths(BEFORE), Arrays.asList(BEFORE), "every path as it was, in the backup too");
        eq(h.now().kids, false, "no kids mode");
        eq(h.pinToLeave() || h.ask || h.anyKids(), false, "nothing asked");
        eq(h.now().mayOpen("any.app"), true, "every app");
        for (String broken : new String[] {"{}", "{\"people\":[]}", "{\"active\":7}", "{\"people\":[{\"id\":1,\"kids\":true}]}"}) {
            Household b = Household.parse(broken);
            eq(b.now().id + "" + b.now().kids + b.people.size(), "1false1", broken);
        }
    }

    private static void others() {
        File files = new File("/f");
        Household h = new Household();
        Household.Person p = h.add("  Anna\n Maria  ");
        eq(p.id + p.name + p.color, "2Anna Maria1", "the second");
        eq(Household.dir(files, 2), new File("/f/people/2"), "its own folder");
        eq(Household.prefs("home-ui", 2), "home-ui-p2", "its own settings");
        List<String> all = h.paths(BEFORE);
        eq(all.subList(0, BEFORE.length), Arrays.asList(BEFORE), "the first one's paths don't move");
        eq(all.contains("files/people/2/recs/tmdb-token") && all.contains("files/people/2/keys.properties") && all.contains("files/people/2/watching/sessions.json")
                && all.contains("shared_prefs/settings-p2.xml") && all.contains("shared_prefs/home-ui-p2.xml"), true, "its files are backed up");
        eq(all.size(), 2 * BEFORE.length - 2, "the home's only once");
        eq(new java.util.HashSet<>(all).size(), all.size(), "no path twice");
        for (int i = 3; i <= Household.MAX; i++) h.add("p" + i);
        eq(h.add("one too many"), null, "five at most");
        h.delete(5);
        eq(h.add("new").id, 6, "an id is never given again");
        h.active = 6;
        p.kids = true;
        p.age = 12;
        p.apps.add("a.b");
        h.ask = true;
        h.pin.choose("0420");
        Household r = Household.parse(h.json());
        eq(r.json(), h.json(), "saved and read");
        eq(r.now().name + r.get(2).age + r.get(2).apps + r.get(2).kids + r.ask + r.next, "new12[a.b]truetrue7", "all of it");
        r.delete(6);
        eq(r.get(6) != null, true, "the one at the TV stays");
        r.active = 1;
        r.delete(6);
        eq(Household.parse(r.json()).add("x").id, 7, "nor after the last one went");
        eq(Household.name("a\"b\\c").equals(Household.parse(named("a\"b\\c")).get(1).name), true, "quotes in a name");
        eq(Household.name("1234567890123456789012345").length(), Household.NAME_MAX, "a long name");
    }

    private static String named(String name) {
        Household h = new Household();
        h.get(1).name = name;
        return h.json();
    }

    private static void rules() {
        Household h = new Household();
        Household.Person kid = h.add("Kid"), other = h.add("Other");
        kid.kids = true;
        kid.apps.add("kids.app");
        eq(h.pinToChange(kid.id), false, "no PIN yet");
        h.pin.choose("1234");
        eq(h.pinToLeave(), false, "from a grown-up's to anyone's: free");
        eq(h.pinToChange(kid.id) && !h.pinToChange(other.id) && !h.pinToChange(1), true, "a kids' one takes it to change");
        h.active = kid.id;
        eq(h.pinToLeave() && h.pinToChange(other.id) && h.pinToChange(1), true, "from a kids' one all of it does");
        eq(h.mayDelete(1) || h.mayDelete(kid.id), false, "not the first, not the one at the TV");
        eq(h.mayBeKids(1), false, "the first is a grown-up's");
        eq(kid.mayOpen("kids.app") && !kid.mayOpen("other.app") && !kid.mayOpen(null), true, "only the allowed apps");
        String was = kid.stamp();
        kid.name = "Kiddo";
        eq(kid.stamp(), was, "a name restarts nothing");
        kid.age = 10;
        eq(kid.stamp().equals(was), false, "an age does");
        h.active = 1;
        h.delete(kid.id);
        eq(h.pin.set(), false, "the PIN goes with the last kids' one");
    }

    private static void pin() {
        Pin p = new Pin();
        eq(p.set() || p.check("0000"), false, "none");
        for (String bad : new String[] {"", "123", "12345", "12a4", null}) eq(Pin.valid(bad), false, "not a PIN: " + bad);
        p.choose("0042");
        String saved = SimklState.json(p.map());
        eq(saved.contains("0042"), false, "the digits aren't kept");
        Pin q = new Pin();
        q.choose("0042");
        eq(SimklState.json(q.map()).equals(saved), false, "another salt each time");
        long now = 1_800_000_000_000L;
        for (int i = 0; i < Pin.FREE; i++) {
            eq(p.waitLeft(now), 0L, "free tries");
            p.tried(now);
            eq(p.check("1111"), false, "wrong");
        }
        eq(p.waitLeft(now), 30_000L, "then a wait");
        p = Pin.of(Simkl.map(Releases.json(SimklState.json(p.map()))));   // the TV started again
        eq(p.waitLeft(now + 10_000), 20_000L, "which a restart doesn't end");
        eq(p.waitLeft(now - 86_400_000L), 30_000L, "nor a clock set back, nor makes longer");
        eq(p.waitLeft(now + 30_000), 0L, "over");
        p.tried(now + 30_000);
        eq(p.waitLeft(now + 30_000), 60_000L, "longer each time");
        for (int i = 0; i < 20; i++) p.tried(now);
        eq(p.waitLeft(now), 3_600_000L, "an hour at most");
        p = Pin.of(p.map());
        eq(p.check("0042"), true, "right");
        eq(p.waitLeft(now), 0L, "and the count starts over");
    }
}
