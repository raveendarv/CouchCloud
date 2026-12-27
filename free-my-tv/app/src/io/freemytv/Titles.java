package io.freemytv;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What to ask TMDB for a title an app plays, when the app hands no picture (JioHotstar, Stremio's sessions): the name
 * of a series or film, not of its episode. Plain Java, so tests/java/TitlesTest.java can run it.
 */
final class Titles {
    private Titles() {}

    // No "[:" inside a class: Android's ICU regex reads it as a Unicode property ("[:alpha:]") and the pattern fails to compile.
    private static final Pattern EPISODE = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])(S\\d{1,2}\\s*[ .:]?\\s*E\\d{1,3}|Season\\s*\\d+[,:]?\\s*Episode\\s*\\d+|Episode\\s*\\d+|Ep\\.?\\s*\\d+)(?![A-Za-z0-9])");
    private static final Pattern EDGES = Pattern.compile("^[\\s:.,\\-–—|]+|[\\s:.,\\-–—|]+$");
    private static final Pattern SEPARATOR = Pattern.compile("\\s+[-–—|]\\s+|:\\s+");   // a dash needs spaces around it (Spider-Man); a colon only after
    /** JioHotstar's web addresses: /in/tv/<show>/<id>/<episode>/<id>, /in/movies/<film>/<id>, /in/shows/<show>/<id>. */
    private static final Pattern HOTSTAR = Pattern.compile("(?i)https?://(?:www\\.)?hotstar\\.com/(?:[a-z]{2}/)?(?:tv|shows|movies|sports|specials|series)/([^/?#]+)/\\d+");
    /**
     * Where JioHotstar's episodes stream from: .../videos/hotstarint/<episode slug>/<show id>/<episode id>/v3/..., or a show's web
     * address .../shows/<slug>/<show id>. A film's stream has one id only (.../videos/hotstarint/v3/<film id>/...).
     */
    private static final Pattern HOTSTAR_SHOW_ID = Pattern.compile("(?i)https?://[^/]*hotstar\\.com/(?:videos/[^/]+/[^/]+/(\\d{6,})/\\d{6,}/|(?:[a-z]{2}/)?(?:tv|shows|series)/[^/]+/(\\d{6,}))");

    /** The title without its episode marks: "S1 E2 The Long Night" → "The Long Night"; "" when it was only marks. */
    static String withoutEpisode(String title) {
        if (title == null) return "";
        String s = EPISODE.matcher(title).replaceAll(" ");
        s = EDGES.matcher(s).replaceAll("");
        return s.replaceAll("\\s{2,}", " ").trim();
    }

    private static final Pattern NUMBERS = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])(?:Season\\s*|S)(\\d{1,2})\\s*[.:,·-]?\\s*(?:Episode\\s*|Ep\\.?\\s*|E)(\\d{1,3})(?![A-Za-z0-9])");

    /** The episode a session names, in its title or its subtitle, as {season, episode}; null when it names none, or two. */
    static int[] episode(String title, String subtitle) {
        int[] out = null;
        for (String text : new String[] {title, subtitle}) {
            Matcher m = NUMBERS.matcher(text == null ? "" : text);
            while (m.find()) {
                int[] found = {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
                if (found[0] == 0 || found[1] == 0 || (out != null && !java.util.Arrays.equals(out, found))) return null;
                out = found;
            }
        }
        return out;
    }

    /** Stremio's id of an episode by IMDb ("tt0903747:1:2") as {season, episode}; null for a film, a special or another catalogue. */
    static int[] stremioEpisode(String video) {
        Matcher m = Pattern.compile("tt\\d+:(\\d{1,4}):(\\d{1,4})").matcher(video == null ? "" : video);
        if (!m.matches()) return null;
        int[] out = {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        return out[0] == 0 || out[1] == 0 ? null : out;
    }

    /** The session's title is this very series ("Dark S1 E2", "Dark - Secrets"), not one whose name only holds it ("Dark Matter"). */
    static boolean isOf(String title, String series) {
        String want = plain(series);
        if (title == null || want.isEmpty()) return false;
        Matcher m = EPISODE.matcher(title);
        String bare = withoutEpisode(title);
        return want.equals(plain(bare)) || want.equals(plain(SEPARATOR.split(bare)[0])) || (m.find() && want.equals(plain(title.substring(0, m.start()))));
    }

    /** The series' name in a JioHotstar web address ("bigg-boss-tamil" → "bigg boss tamil"), or null. */
    static String hotstarShow(String uri) {
        if (uri == null) return null;
        Matcher m = HOTSTAR.matcher(uri);
        if (!m.find()) return null;
        String slug = m.group(1).replace('-', ' ').replace('+', ' ').trim();
        if (slug.isEmpty() || slug.matches("\\d+")) return null;
        try {
            slug = java.net.URLDecoder.decode(slug, "UTF-8");
        } catch (Exception ignored) {
        }
        return slug;
    }

    /** The show an episode belongs to, as JustWatch links it for the Android TV app ("hotstar://content/<show id>"), or null. */
    static String hotstarShowLink(String uri) {
        if (uri == null) return null;
        Matcher m = HOTSTAR_SHOW_ID.matcher(uri);
        if (!m.find()) return null;
        String id = m.group(1) != null ? m.group(1) : m.group(2);
        return "hotstar://content/" + id;
    }

    /**
     * What to search, in order: the show the app named apart from the episode; the title without episode marks; its
     * first part before a dash or colon ("Bigg Boss Tamil - Day 22", "The Office: Diversity Day"); the title as it is.
     * No duplicates (case aside), nothing shorter than 2 characters.
     */
    static List<String> queries(String show, String title) {
        List<String> out = new ArrayList<>();
        add(out, show);
        String bare = withoutEpisode(title);
        add(out, bare);
        String[] parts = SEPARATOR.split(bare);
        if (parts.length > 1) add(out, EDGES.matcher(parts[0]).replaceAll(""));
        add(out, title);
        return out;
    }

    private static void add(List<String> out, String q) {
        if (q == null) return;
        q = q.trim();
        if (q.length() < 2) return;
        for (String x : out) if (x.equalsIgnoreCase(q)) return;
        out.add(q);
    }

    /** One line for the lookups file: tells a lookup made with other words (the title or show changed) from this one. */
    static String signature(String show, String title) {
        return String.join("\n", queries(show, title)).toLowerCase(Locale.ROOT);
    }

    /**
     * A search result's place while you type: how well its name (or its original one) fits the words so far, then how
     * well known it is (TMDB's votes, and its popularity now) and how new (a title of the last 3 years, or one coming).
     * A better fit is worth 3; fame runs from 0 to ~6, so a film everyone knows passes an unknown one that fits a step better.
     */
    static double searchRank(String query, String title, String original, int votes, double popularity, long releasedAt, long now) {
        String q = plain(query);
        double fit = Math.max(fit(q, title), fit(q, original));
        double fame = Math.log10(1 + Math.max(0, votes)) + 0.5 * Math.log10(1 + Math.max(0, popularity));   // 0 to ~6
        double years = releasedAt <= 0 ? 99 : (now - releasedAt) / (365.25 * 86400_000d);
        double fresh = years < 0 ? 1 : Math.max(0, 1.5 * (1 - years / 3));
        return 3 * fit + fame + fresh;
    }

    /** A plainer spelling of the words, for when nothing is named as typed: no doubled letters, ck as k, ee as i, oo as u. */
    static String looser(String query) {
        return query.trim().toLowerCase(java.util.Locale.ROOT).replace("ck", "k").replace("ee", "i").replace("oo", "u").replaceAll("(.)\\1+", "$1");
    }

    /**
     * The name is the words but for a slip: a letter wrong, missing or too many (one, and one more from 9 letters on, every
     * 5), spaces and a leading "the" aside. The words may stop before the name does ("ponniyan selvan": "Ponniyin Selvan: Part Two").
     */
    static boolean near(String query, String name) {
        String q = squeezed(query), n = squeezed(name);
        if (q.length() < 4 || n.isEmpty()) return false;
        int[] row = new int[n.length() + 1], next = new int[n.length() + 1];
        for (int j = 0; j <= n.length(); j++) row[j] = j;
        for (int i = 1; i <= q.length(); i++) {   // the edit distance from the words to each start of the name
            next[0] = i;
            for (int j = 1; j <= n.length(); j++) {
                next[j] = Math.min(Math.min(next[j - 1], row[j]) + 1, row[j - 1] + (q.charAt(i - 1) == n.charAt(j - 1) ? 0 : 1));
            }
            int[] t = row;
            row = next;
            next = t;
        }
        int slips = q.length();
        for (int j = 0; j <= n.length(); j++) slips = Math.min(slips, row[j]);
        return slips <= Math.max(1, (q.length() + 1) / 5);
    }

    private static String squeezed(String s) {
        return plain(s).replaceFirst("^(the|an|a) ", "").replace(" ", "");
    }

    /** Lower case, anything but letters and digits a space ("Spider-Man" has a word "man"). */
    static String plain(String s) {
        return s == null ? "" : s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /** 2.5: the name is the query; 2: it starts with it; 1: one of its words does; 0: TMDB matched something else. */
    static double fit(String q, String name) {
        String n = plain(name);
        q = plain(q);
        if (q.isEmpty() || n.isEmpty()) return 0;
        if (n.equals(q)) return 2.5;   // just above a start: a row of unknown films named exactly so mustn't bury the known one
        if (n.startsWith(q)) return 2;
        return (" " + n).contains(" " + q) ? 1 : 0;
    }

    private static final Pattern NETFLIX_EPISODE = Pattern.compile(
            "\"__typename\":\"Season\",\"episodes\"|\"__typename\":\"Episode\",\"videoId\":(\\d+),\"number\":(\\d+)");

    /**
     * Netflix's own page of a series lists every episode with its id (JustWatch gives them all the series' id):
     * "season:episode" → id.
     * shortcut: seasons are counted in the page's order, so a show Netflix cuts into other seasons than TMDB gets the wrong episode; match by the episodes' names then.
     */
    static Map<String, String> netflixEpisodes(String page) {
        Map<String, String> out = new HashMap<>();
        Matcher m = NETFLIX_EPISODE.matcher(page);
        int season = 0;
        while (m.find()) {
            if (m.group(1) == null) season++;
            else if (season > 0) out.put(season + ":" + m.group(2), m.group(1));
        }
        return out;
    }
}
