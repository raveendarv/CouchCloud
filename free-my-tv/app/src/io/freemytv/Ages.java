package io.freemytv;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A kids' profile's rules about age ratings: from which age a country's rating is meant, and which rating of a title
 * counts. What isn't certain is UNKNOWN, and UNKNOWN is hidden. Plain Java (tools/test.sh); Kids asks TMDB and hides.
 */
final class Ages {
    static final int UNKNOWN = -1;
    /** What a parent can choose: titles rated up to this age. */
    static final int[] CHOICES = {6, 8, 10, 12, 14, 16};

    private Ages() {}

    /**
     * Each country's ratings that aren't an age by themselves, for films and series ("TV-…" and the like). One where a parent's
     * judgement is asked for (PG) counts from 8, as the British board words it. A number is read by NUMBER, in any country.
     */
    private static final String[] TABLE = {
            "US G=0 PG=8 PG-13=13 R=17 NC-17=18 TV-Y=0 TV-Y7=7 TV-Y7-FV=7 TV-G=0 TV-PG=8 TV-14=14 TV-MA=17",
            "GB U=0 UC=0 PG=8 R18=18",
            "IE G=0 PG=8",
            "IN U=0 UA=12 U/A=12 A=18 S=18",
            "CA G=0 PG=8 R=18 A=18 C=0",
            "AU G=0 P=0 C=5 PG=8 M=15 MA=15 AV=15 R=18 X=18",
            "NZ G=0 PG=8 M=16 R=18",
            "DE FSK0=0", "AT FSK0=0",
            "FR U=0 TP=0",
            "ES A=0 A/I=0 AI=0 APTA=0 TP=0 I=0 ERI=0 X=18",
            "IT T=0",
            "PT PÚBLICOS=0 TODOS=0",
            "BR L=0 AL=0",
            "NL AL=0", "BE AL=0 KT=0 KT/EA=0",
            "SE BTL=0", "DK A=0", "NO A=0", "FI S=0", "IS L=0",
            "JP G=0", "KR ALL=0",
            "MX AA=0 A=0 B=12 C=18 D=18",
            "AR ATP=0", "CL TE=0", "CO T=0", "PE APT=0",
            "HU KN=0", "BG A=0 B=0 C=12 D=16 X=18", "CZ U=0", "SK U=0", "RO AG=0 AP=8", "GR K=0",
            "SG G=0 PG=8", "HK I=0 IIA=8 IIB=16 III=18", "PH G=0 PG=8 X=18", "MY U=0", "ID SU=0", "TH G=0 P=0",
            "ZA A=0 PG=8",
    };
    private static final Map<String, Map<String, Integer>> KNOWN = new HashMap<>();
    static {
        for (String line : TABLE) {
            String[] parts = line.split(" ");
            Map<String, Integer> m = new HashMap<>();
            for (int i = 1; i < parts.length; i++) {
                int eq = parts[i].lastIndexOf('=');
                m.put(parts[i].substring(0, eq), Integer.parseInt(parts[i].substring(eq + 1)));
            }
            KNOWN.put(parts[0], m);
        }
    }
    /** "12", "12A", "12+", "+13", "PG-12", "R15+", "M/6", "K-7", "UA 13+", "FSK 16", "VM14": from that age. */
    private static final Pattern NUMBER = Pattern.compile("(?:\\+|FSK ?|K-?|M/|VM ?|PG-?|RP|R-?|NC-?|MA ?|M|UA ?|U/A ?|B-?|C|P)?([0-9]{1,2})(?:A|\\+)?");

    /** From which age `rating` of `country` is meant, or UNKNOWN. */
    static int age(String country, String rating) {
        String r = rating == null ? "" : rating.trim().toUpperCase(Locale.ROOT);
        Map<String, Integer> known = KNOWN.get(country);
        Integer age = known == null ? null : known.get(r);
        if (age != null) return age;
        Matcher m = NUMBER.matcher(r);
        if (!m.matches()) return UNKNOWN;
        int n = Integer.parseInt(m.group(1));
        return n <= 21 ? n : UNKNOWN;
    }

    /** Says there is no rating, not what it is. */
    private static boolean none(String rating) {
        String r = rating == null ? "" : rating.trim().toUpperCase(Locale.ROOT);
        return r.isEmpty() || r.equals("NR") || r.equals("UR") || r.equals("UNRATED") || r.equals("NOT RATED");
    }

    /**
     * A title's age by its `ratings` ({country, rating}): the region's, the strictest when there are several (cinema, disc); without
     * one, the US's the same way. A rating we can't read in the region is not looked past: UNKNOWN.
     */
    static int of(String region, List<String[]> ratings) {
        for (String country : new String[] {region, "US"}) {
            int age = UNKNOWN;
            boolean unread = false;
            for (String[] r : ratings) {
                if (!country.equals(r[0]) || none(r[1])) continue;
                int a = age(country, r[1]);
                unread |= a == UNKNOWN;
                age = Math.max(age, a);
            }
            if (unread) return UNKNOWN;
            if (age != UNKNOWN) return age;
        }
        return UNKNOWN;
    }

    static boolean suits(int age, int limit) { return age != UNKNOWN && age <= limit; }

    private static final Pattern TITLE = Pattern.compile("/(movie|tv)/([0-9]+)(?:[/?].*)?");

    /** The title a TMDB path is about ("/movie/603?…" → "movie:603"), or null. */
    static String title(String path) {
        Matcher m = TITLE.matcher(path);
        return m.matches() ? m.group(1) + ":" + m.group(2) : null;
    }

    /** Countries whose film ratings TMDB can compare for us, from the lowest. */
    private static final String[] COMPARED = {"US G PG PG-13 R", "GB U PG 12A 15", "IN U UA", "DE 0 6 12 16", "FR U 12 16", "BR L 10 12 14 16"};

    /**
     * A discover query asked so that fewer of its titles have to be hidden: films by their rating (the region's for its own
     * languages, the US's for the rest), series for a young child by genre. The path itself for any other. It only makes the
     * rows fuller: each title is still checked.
     */
    static String discover(String path, String region, int limit) {
        if (path.startsWith("/discover/tv?")) {
            return limit > 12 || path.contains("with_genres=") ? path : path + "&with_genres=10762%7C16%7C10751";   // Kids, Animation, Family
        }
        if (!path.startsWith("/discover/movie?")) return path;
        boolean english = path.contains("with_original_language=en") || !path.contains("with_original_language=");
        String country = "US", highest = "";
        for (String line : COMPARED) if (!english && line.startsWith(region + " ")) country = region;
        for (String line : COMPARED) {
            String[] l = line.split(" ");
            for (int i = 1; l[0].equals(country) && i < l.length; i++) if (suits(age(country, l[i]), limit)) highest = l[i];
        }
        return path + "&certification_country=" + country + "&certification.lte=" + highest;
    }
}
