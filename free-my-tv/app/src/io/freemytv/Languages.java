package io.freemytv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The languages of the films and series you watch: the ones there are to choose, and what a choice does to the home
 * screen's tabs. Plain Java (tools/test.sh).
 */
final class Languages {
    /** TMDB original_language codes, with their English names. */
    private static final String[][] ALL = {
            {"en", "English"}, {"es", "Spanish"}, {"pt", "Portuguese"}, {"fr", "French"}, {"de", "German"}, {"it", "Italian"},
            {"hi", "Hindi"}, {"ta", "Tamil"}, {"te", "Telugu"}, {"ml", "Malayalam"}, {"kn", "Kannada"}, {"bn", "Bengali"},
            {"mr", "Marathi"}, {"pa", "Punjabi"}, {"gu", "Gujarati"}, {"ko", "Korean"}, {"ja", "Japanese"}, {"zh", "Chinese"}, {"th", "Thai"},
            {"id", "Indonesian"}, {"vi", "Vietnamese"}, {"tl", "Filipino"}, {"nl", "Dutch"}, {"sv", "Swedish"}, {"da", "Danish"},
            {"no", "Norwegian"}, {"fi", "Finnish"}, {"pl", "Polish"}, {"cs", "Czech"}, {"ro", "Romanian"}, {"el", "Greek"},
            {"tr", "Turkish"}, {"ru", "Russian"}, {"uk", "Ukrainian"}, {"ar", "Arabic"}, {"he", "Hebrew"}, {"fa", "Persian"}, {"ur", "Urdu"},
    };
    /** The Pan-India tab's. */
    static final List<String> PAN = Arrays.asList("ml", "te", "hi", "kn");
    /** At most this many: each tab is a list to fetch and pictures to keep, and a hold menu shows them all. */
    static final int MAX = 8, MAX_LOW_RAM = 4;

    private Languages() {}

    /** "ta" → "Tamil"; a code that isn't in the list as it is. */
    static String name(String code) {
        for (String[] l : ALL) if (l[0].equals(code)) return l[1];
        return code;
    }

    static boolean known(String code) { return !name(code).equals(code); }

    static List<String> codes() {
        List<String> out = new ArrayList<>();
        for (String[] l : ALL) out.add(l[0]);
        return out;
    }

    /** The codes in `csv`, known ones, without repeats, MAX at most. */
    static List<String> parse(String csv) {
        List<String> out = new ArrayList<>();
        for (String s : csv.split(",")) {
            String code = s.trim().toLowerCase(Locale.ROOT);
            if (known(code) && !out.contains(code) && out.size() < MAX) out.add(code);
        }
        return out;
    }

    /** Before anyone chose: the language of the menus, the TV's, and English. */
    static List<String> guess(String menus, String tv) {
        return parse(tmdb(menus) + "," + tmdb(tv) + ",en");
    }

    /** "pt-BR" → "pt"; Norwegian and Java's old Indonesian and Hebrew codes as TMDB has them. */
    private static String tmdb(String tag) {
        String l = tag.replaceAll("[-_].*", "").toLowerCase(Locale.ROOT);
        return l.equals("nb") || l.equals("nn") ? "no" : l.equals("in") ? "id" : l.equals("iw") ? "he" : l;
    }

    /** The id of a language's tab. Tamil and English keep the ones they always had: lists, rows and saved tabs are kept by it. */
    static String tab(String code) {
        return code.equals("ta") ? "ta" : code.equals("en") ? "en-movie" : "lang-" + code;
    }

    /**
     * The tabs (ids, comma separated) after the languages went from `before` to `now`: a language that goes takes its
     * tab along; a new one's tab comes after the other languages' (none for one Pan-India shows already); the languages' tabs follow the
     * new order only if the order was what changed. The other tabs keep their places.
     */
    static String tabs(String csv, List<String> before, List<String> now) {
        List<String> ids = new ArrayList<>();
        for (String s : csv.split(",")) if (!s.trim().isEmpty()) ids.add(s.trim());
        List<String> kept = new ArrayList<>(before), keptNow = new ArrayList<>(now), order = new ArrayList<>();
        kept.retainAll(now);
        keptNow.retainAll(before);
        for (String l : before) if (!now.contains(l)) ids.remove(tab(l));
        for (String l : now) order.add(tab(l));
        if (!kept.equals(keptNow)) Rows.reorder(ids, order);
        for (String l : now) {
            if (before.contains(l) || ids.contains(tab(l)) || (PAN.contains(l) && ids.contains("pan"))) continue;
            int at = ids.isEmpty() || !ids.get(0).equals("trending") ? 0 : 1;
            for (int i = 0; i < ids.size(); i++) if (order.contains(ids.get(i))) at = i + 1;
            ids.add(at, tab(l));
        }
        return String.join(",", ids);
    }
}
