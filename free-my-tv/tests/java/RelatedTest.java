package io.freemytv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class RelatedTest {
    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static Set<Integer> g(Integer... ids) {
        return new HashSet<>(Arrays.asList(ids));
    }

    private static Related.Item it(int id, String lang, Integer... genres) {
        return new Related.Item(id, lang, g(genres));
    }

    private static List<Integer> ids(List<Related.Item> items) {
        List<Integer> out = new ArrayList<>();
        for (Related.Item i : items) out.add(i.id);
        return out;
    }

    public static void main(String[] args) {
        Set<Integer> action = g(28, 53);   // Vikram: Action, Thriller
        Set<Integer> none = Collections.emptySet();
        // TMDB's list for Vikram: two Tamil films, then English ones; one shares no genre, one is a cartoon
        List<Related.Item> recs = Arrays.asList(it(1, "en", 28), it(2, "ta", 28, 80), it(3, "en", 35), it(4, "ta", 53),
                it(5, "en", 28, 16), it(6, "en", 53), it(2, "ta", 28));
        List<Related.Item> kept = Related.keep("ta", action, recs, g(99));
        eq(Arrays.asList(2, 4, 1, 6), ids(kept), "own language first, a shared genre, no cartoon, no repeat");
        eq(Arrays.asList(4, 1, 6), ids(Related.keep("ta", action, recs, g(2))), "excluded: itself, the collection, the hidden ones");
        eq("resident evil", Related.franchise("Resident Evil: Welcome to Raccoon City"), "a film's franchise: no subtitle");
        eq("avengers", Related.franchise("The Avengers"), "a film's franchise: no The");
        eq("resident evil", Related.collection("Resident Evil (Animated) Collection"), "a collection's franchise: no qualifier");
        eq("avengers", Related.collection("The Avengers Collection"), "a collection's franchise: no The");
        eq("batman: knightfall", Related.collection("Batman: Knightfall Collection"), "another story's collection isn't Batman's");
        eq("alien sharks", Related.collection("Alien Sharks Collection"), "a longer name isn't Alien's");
        eq(true, Related.wantsTopUp("ta", kept), "2 Tamil titles: top up");
        eq(false, Related.wantsTopUp("en", kept), "English: never topped up");
        eq(false, Related.wantsTopUp("", kept), "no language known: not topped up");

        List<Related.Item> discover = Arrays.asList(it(4, "ta", 28), it(10, "ta", 28), it(11, "ta", 18), it(12, "ta", 53), it(13, "te", 28),
                it(14, "ta", 28, 10751), it(15, "ta", 28), it(16, "ta", 28), it(17, "ta", 28), it(18, "ta", 28), it(19, "ta", 28));
        List<Related.Item> row = Related.merge("ta", action, kept, discover, g(99));
        eq(Arrays.asList(2, 4, 10, 12, 15, 16, 17, 18, 1, 6), ids(row),
                "kept Tamil, discover to 8 (no repeat, no other language, genre and family rules), then the rest");

        Set<Integer> horrorComedy = g(27, 35);   // Aranmanai
        Related.Item superDeluxe = it(432011, "ta", 35, 53, 18, 80);
        Related.Item jailer = it(937020, "ta", 28, 35);
        Related.Item horror = it(20, "ta", 27);
        Related.Item comedyHorror = it(21, "ta", 27, 35);
        List<Related.Item> horrorDiscover = Arrays.asList(superDeluxe, jailer, horror, comedyHorror);
        Related.rankDiscover(horrorComedy, horrorDiscover);
        eq(Arrays.asList(21, 20), ids(Related.merge("ta", horrorComedy, Collections.emptyList(), horrorDiscover, none)),
                "Aranmanai's fallback ranks Tamil horror-comedy first and drops non-horror comedies");
        eq(Arrays.asList(21), ids(Related.keep("ta", horrorComedy, Arrays.asList(jailer, comedyHorror), none)),
                "TMDB's recommendations for a horror film must also have horror");
        eq(Arrays.asList("27,35", "27"), Related.discoverQueries(new LinkedHashSet<>(Arrays.asList(27, 35))), "Aranmanai: horror comedies, then horror");
        eq(Arrays.asList("53,28,878", "878", "53,28", "53"), Related.discoverQueries(new LinkedHashSet<>(Arrays.asList(53, 28, 878, 80))),
                "all three leading genres, the telling one alone, then wider");
        eq(Arrays.asList("18"), Related.discoverQueries(g(18)), "one genre: asked once");
        eq(Collections.emptyList(), Related.discoverQueries(none), "no genre: nothing to ask");
        List<Related.Item> epics = Arrays.asList(it(30, "ta", 28, 18), it(31, "ta", 36, 18), it(32, "ta", 28, 12, 36));
        Related.rankDiscover(new LinkedHashSet<>(Arrays.asList(28, 12, 36)), epics);
        eq(Arrays.asList(32, 31, 30), ids(epics), "Ponniyin Selvan: the same mix, then history (a telling genre) before action");

        List<Related.Item> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(it(100 + i, "en", 28));
        eq(Related.MAX, Related.merge("en", action, Related.keep("en", action, many, none), Collections.<Related.Item>emptyList(), none).size(), "at most MAX cards");
        eq(0, Related.merge("ta", action, Collections.<Related.Item>emptyList(), Collections.<Related.Item>emptyList(), none).size(), "nothing: an empty row (hidden)");

        eq(true, Related.fits(none, it(1, "en", 35)), "a title without genres: nothing to compare");
        eq(true, Related.fits(action, it(1, "en")), "a recommendation without genres: kept");
        eq(false, Related.fits(none, it(1, "en", 16)), "a cartoon after a title without genres: no");
        eq(true, Related.fits(g(16, 10751), it(1, "en", 16, 10751)), "a cartoon after a cartoon");
        eq(false, Related.fits(g(10765, 18), it(1, "en", 10762, 10765)), "a kids' series after a grown-up one: no");
        System.out.println("RelatedTest: ok");
    }
}
