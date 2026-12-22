package io.freemytv;

import java.util.ArrayList;
import java.util.List;

/** tools/test.sh runs this: which titles a kids' profile may see. */
final class AgesTest {
    static void eq(Object got, Object want, String what) {
        if (!String.valueOf(got).equals(String.valueOf(want))) throw new AssertionError(what + ": " + got + ", not " + want);
    }

    static List<String[]> of(String... pairs) {
        List<String[]> out = new ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) out.add(new String[] {pairs[i], pairs[i + 1]});
        return out;
    }

    public static void main(String[] a) {
        String[][] ages = {{"US", "G", "0"}, {"US", "PG", "8"}, {"US", "PG-13", "13"}, {"US", "R", "17"}, {"US", "NC-17", "18"}, {"US", "TV-Y7", "7"},
                {"US", "TV-14", "14"}, {"US", "TV-MA", "17"}, {"US", "NR", "-1"}, {"GB", "U", "0"}, {"GB", "12A", "12"}, {"GB", "R18", "18"},
                {"IN", "U", "0"}, {"IN", "UA", "12"}, {"IN", "UA 7+", "7"}, {"IN", "UA 13+", "13"}, {"IN", "UA 16+", "16"}, {"IN", "A", "18"}, {"IN", "S", "18"},
                {"DE", "0", "0"}, {"DE", "16", "16"}, {"FR", "TP", "0"}, {"BR", "L", "0"}, {"BR", "14", "14"}, {"AU", "M", "15"}, {"AU", "MA15+", "15"}, {"AU", "MA 15+", "15"},
                {"AU", "R18+", "18"}, {"CA", "14A", "14"}, {"CA", "18+", "18"}, {"PT", "M/12", "12"}, {"JP", "PG12", "12"}, {"JP", "R15+", "15"}, {"KR", "ALL", "0"}, {"KR", "19", "19"},
                {"MX", "B-15", "15"}, {"MX", "C", "18"}, {"MX", "A", "0"}, {"DK", "A", "0"}, {"FI", "K-16", "16"}, {"IT", "VM18", "18"}, {"RU", "6+", "6"}, {"SG", "NC16", "16"}, {"SG", "R21", "21"},
                {"HK", "III", "18"}, {"ES", "APTA", "0"}, {"NL", "AL", "0"}, {"AR", "+13", "13"},
                {"XX", "G", "-1"}, {"DE", "G", "-1"}, {"FR", "A", "-1"}, {"US", "", "-1"}, {"US", "E", "-1"}, {"US", "99", "-1"}, {"US", "2019", "-1"}, {"US", "12B", "-1"}, {"US", null, "-1"}, {"US", " pg ", "8"}};
        for (String[] t : ages) eq(Ages.age(t[0], t[1]), t[2], t[0] + " " + t[1]);

        eq(Ages.of("IN", of("IN", "UA", "US", "G")), 12, "the region's comes first");
        eq(Ages.of("IN", of("IN", "", "US", "PG")), 8, "an empty one: the US's");
        eq(Ages.of("IN", of("GB", "U")), -1, "another country's doesn't count");
        eq(Ages.of("US", of("US", "PG", "US", "R", "US", "NR")), 17, "the strictest");
        eq(Ages.of("IN", of("IN", "ZZ", "US", "G")), -1, "one that can't be read hides the title");
        eq(Ages.of("US", of("US", "G", "US", "ZZ")), -1, "also next to one that can");
        eq(Ages.of("US", of("US", "NR")), -1, "unrated");
        eq(Ages.of("US", of()), -1, "nothing");
        eq(Ages.suits(-1, 16), false, "unknown is hidden");
        eq(Ages.suits(8, 8), true, "up to and with");
        eq(Ages.suits(13, 12), false, "older");

        eq(Ages.title("/movie/603?language=en"), "movie:603", "title");
        eq(Ages.title("/tv/5/season/2?x=1"), "tv:5", "a season's");
        eq(Ages.title("/tv/5"), "tv:5", "bare");
        eq(Ages.title("/movie/popular?language=en"), null, "a list");
        eq(Ages.title("/collection/10"), null, "a collection");

        eq(Ages.discover("/discover/movie?x=1", "IN", 8), "/discover/movie?x=1&certification_country=US&certification.lte=PG", "any language");
        eq(Ages.discover("/discover/movie?with_original_language=ta", "IN", 8), "/discover/movie?with_original_language=ta&certification_country=IN&certification.lte=U", "the region's language");
        eq(Ages.discover("/discover/movie?with_original_language=ta", "ZA", 14), "/discover/movie?with_original_language=ta&certification_country=US&certification.lte=PG-13", "a region TMDB isn't asked for");
        eq(Ages.discover("/discover/tv?x=1", "US", 8), "/discover/tv?x=1&with_genres=10762%7C16%7C10751", "series for a child");
        eq(Ages.discover("/discover/tv?x=1", "US", 14), "/discover/tv?x=1", "for a teenager");
        eq(Ages.discover("/search/movie?query=x", "US", 8), "/search/movie?query=x", "not a discover query");
        for (int limit : Ages.CHOICES) for (String c : new String[] {"US", "GB", "IN", "DE", "FR", "BR"}) {
            if (Ages.discover("/discover/movie?with_original_language=ta", c, limit).endsWith("=")) throw new AssertionError(c + " " + limit);
        }
        System.out.println("AgesTest: passed");
    }
}
