package io.freemytv;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The people who share the TV: who there is, who is at it, and where each one's things are kept. The only place that
 * knows a profile's paths. The first profile is what the TV had before there were any: it keeps the paths it always had,
 * and can't be deleted. Another one's files are in files/people/<id>, laid out the same. An id is never given twice, so
 * nothing left of a deleted profile can turn up in a new one's. Plain Java (tools/test.sh); People reads and writes it.
 */
final class Household {
    static final String FILE = "people.json";   // in getFilesDir(); no file: one profile
    static final int FIRST = 1, MAX = 5, NAME_MAX = 20;
    static final int[] COLORS = {0xFF3E7BFA, 0xFFE5484D, 0xFF2E9E6B, 0xFFF29D38, 0xFF9B5DE5, 0xFF1FA7B8};
    static final int DEFAULT_AGE = 8;

    static final class Person {
        final int id;
        String name = "";        // "": never named (the first one, until someone does)
        int color;               // in COLORS
        boolean kids;
        int age = DEFAULT_AGE;   // kids: titles rated up to this age
        List<String> apps = new ArrayList<>();   // kids: the apps they may open, by package

        Person(int id) { this.id = id; }

        /** What a running process was started with; another one: it must start again. */
        String stamp() { return id + "|" + kids + (kids ? "|" + age + "|" + apps : ""); }

        boolean mayOpen(String pkg) { return !kids || (pkg != null && apps.contains(pkg)); }
    }

    final List<Person> people = new ArrayList<>();
    int active = FIRST;
    int next = FIRST + 1;
    boolean ask;             // who's watching, when the TV wakes
    Pin pin = new Pin();     // one for all the kids' profiles

    Household() { people.add(new Person(FIRST)); }

    Person get(int id) {
        for (Person p : people) if (p.id == id) return p;
        return null;
    }

    /** Who is at the TV; the first one when the file names somebody who is gone. */
    Person now() {
        Person p = get(active);
        return p != null ? p : get(FIRST);
    }

    /** A new profile, or null when there are MAX. */
    Person add(String name) {
        if (people.size() >= MAX) return null;
        Person p = new Person(next++);
        p.name = name(name);
        for (int c = 0; c < COLORS.length; c++) {   // the first color nobody has
            boolean taken = false;
            for (Person o : people) taken |= o.color == c;
            if (!taken) { p.color = c; break; }
        }
        people.add(p);
        return p;
    }

    /** Not the first one, nor the one at the TV. */
    boolean mayDelete(int id) { return id != FIRST && id != now().id && get(id) != null; }

    /** The PIN goes with the last kids' profile. */
    boolean delete(int id) {
        if (!mayDelete(id)) return false;
        people.remove(get(id));
        if (!anyKids()) pin = new Pin();
        return true;
    }

    /** The first profile never becomes a kids' one: somebody must be able to look after the TV. */
    boolean mayBeKids(int id) { return id != FIRST; }

    boolean anyKids() {
        for (Person p : people) if (p.kids) return true;
        return false;
    }

    /** Leaving a kids' profile takes the PIN (forgotten and reset over ADB: there is none to ask for). */
    boolean pinToLeave() { return now().kids && pin.set(); }

    /** Changing or deleting this one does. */
    boolean pinToChange(int id) {
        Person p = get(id);
        return pinToLeave() || (p != null && p.kids && pin.set());
    }

    static String name(String typed) {
        String s = typed == null ? "" : typed.replaceAll("\\s+", " ").trim();
        if (s.length() <= NAME_MAX) return s;
        int end = Character.isHighSurrogate(s.charAt(NAME_MAX - 1)) ? NAME_MAX - 1 : NAME_MAX;
        return s.substring(0, end).trim();
    }

    // MARK: - Where a profile's things are

    /** What takes the place of getFilesDir() for what is somebody's own (recs, watching, their Stremio key). */
    static File dir(File files, int id) {
        return id == FIRST ? files : new File(files, "people/" + id);
    }

    /** The name of a SharedPreferences file with somebody's own settings. */
    static String prefs(String name, int id) {
        return id == FIRST ? name : name + "-p" + id;
    }

    /** A profile's own SharedPreferences, all of them (deleting the profile). */
    static final String[] OWN_PREFS = {"settings", "home-ui", "recs"};

    /** The home's, not one person's: only once in the backup. */
    private static final List<String> SHARED = java.util.Arrays.asList("files/home-state.json", "files/remote-keys.txt", "files/" + FILE);

    /** Where a path of the first profile's (relative to the app's data) is for another one; null: it is the home's. */
    static String path(String first, int id) {
        if (id == FIRST) return first;
        if (SHARED.contains(first)) return null;
        if (first.startsWith("files/")) return "files/people/" + id + first.substring("files".length());
        if (first.startsWith("shared_prefs/") && first.endsWith(".xml")) {
            return "shared_prefs/" + prefs(first.substring("shared_prefs/".length(), first.length() - ".xml".length()), id) + ".xml";
        }
        throw new IllegalArgumentException(first);
    }

    /** Everything to back up: `first`'s paths, then the same of every other profile. */
    List<String> paths(String[] first) {
        List<String> out = new ArrayList<>();
        for (Person p : people) {
            for (String f : first) {
                String path = path(f, p.id);
                if (path != null) out.add(path);
            }
        }
        return out;
    }

    // MARK: - The file

    String json() {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("version", 1);
        o.put("active", active);
        o.put("next", next);
        o.put("ask", ask);
        List<Object> all = new ArrayList<>();
        for (Person p : people) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.id);
            m.put("name", p.name);
            m.put("color", p.color);
            m.put("kids", p.kids);
            m.put("age", p.age);
            m.put("apps", p.apps);
            all.add(m);
        }
        o.put("people", all);
        if (pin.set()) o.put("pin", pin.map());
        return SimklState.json(o);
    }

    /** Bad text: IllegalArgumentException. The first profile is always there, whatever the text says. */
    static Household parse(String text) {
        Object root = Releases.json(text);
        if (!(root instanceof Map)) throw new IllegalArgumentException("not a household");
        Map<?, ?> o = (Map<?, ?>) root;
        Household h = new Household();
        h.active = (int) Simkl.number(o, "active", FIRST);
        h.ask = Boolean.TRUE.equals(o.get("ask"));
        Object all = o.get("people");
        for (Object each : all instanceof Collection ? (Collection<?>) all : new ArrayList<>()) {
            Map<?, ?> m = Simkl.map(each);
            int id = (int) Simkl.number(m, "id", 0);
            if (id < FIRST || (id != FIRST && (h.get(id) != null || h.people.size() >= MAX))) continue;
            Person p = id == FIRST ? h.get(FIRST) : new Person(id);
            if (id != FIRST) h.people.add(p);
            p.name = name(Simkl.text(m, "name"));
            p.color = (int) Math.floorMod(Simkl.number(m, "color", 0), (long) COLORS.length);
            p.kids = h.mayBeKids(id) && Boolean.TRUE.equals(m.get("kids"));
            p.age = (int) Simkl.number(m, "age", DEFAULT_AGE);
            Object apps = m.get("apps");
            for (Object a : apps instanceof Collection ? (Collection<?>) apps : new ArrayList<>()) if (a instanceof String) p.apps.add((String) a);
            h.next = Math.max(h.next, id + 1);
        }
        h.next = Math.max(h.next, (int) Simkl.number(o, "next", 0));
        h.pin = Pin.of(Simkl.map(o.get("pin")));
        return h;
    }
}
