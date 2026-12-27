package io.freemytv;

import java.util.Arrays;
import java.util.List;

/** Run by tools/test.sh. */
public class TitlesTest {
    private static int failures;

    private static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL " + what + ": wanted " + want + ", got " + got);
        }
    }

    public static void main(String[] args) {
        eq("The Long Night", Titles.withoutEpisode("S1 E2 The Long Night"), "leading S1 E2");
        eq("The Long Night", Titles.withoutEpisode("The Long Night - S01E02"), "trailing S01E02");
        eq("Bigg Boss Tamil", Titles.withoutEpisode("Bigg Boss Tamil: Episode 22"), "Episode n");
        eq("Bigg Boss Tamil", Titles.withoutEpisode("Bigg Boss Tamil Ep. 22"), "Ep. n");
        eq("", Titles.withoutEpisode("Episode 5"), "only the mark");
        eq("Jailer", Titles.withoutEpisode("Jailer"), "a film");
        eq("Sesame Street", Titles.withoutEpisode("Sesame Street"), "an S inside a word stays");
        eq("Steps 2", Titles.withoutEpisode("Steps 2"), "a word ending in s then a number is no episode");

        eq("bigg boss tamil", Titles.hotstarShow("https://www.hotstar.com/in/tv/bigg-boss-tamil/13485/day-22/1271345678"), "tv address");
        eq("jailer", Titles.hotstarShow("https://www.hotstar.com/in/movies/jailer/1271155444?utm=x"), "movie address");
        eq("the office", Titles.hotstarShow("https://hotstar.com/shows/the-office/1260000001"), "no country");
        eq(null, Titles.hotstarShow("hotstar://content/1271155444"), "the app's own scheme has no name");
        eq(null, Titles.hotstarShow("https://www.hotstar.com/in/1271155444"), "an id alone");
        eq(null, Titles.hotstarShow(null), "null");

        eq("hotstar://content/1260168231", Titles.hotstarShowLink("https://hses9.hotstar.com/videos/hotstarint/standingtogether/1260168231/1271668637/v3/1785727033353/c811af9e.m3u8"), "an episode's stream names its show");
        String netflix = "{\"__typename\":\"Season\",\"episodes\":{\"edges\":[{\"node\":{\"__typename\":\"Episode\",\"videoId\":80098733,\"number\":1,\"x\":1}}]}},"
                + "{\"__typename\":\"Season\",\"episodes\":{\"edges\":[{\"node\":{\"__typename\":\"Episode\",\"videoId\":80107403,\"number\":1}},{\"node\":{\"__typename\":\"Episode\",\"videoId\":80107404,\"number\":2}}]}}";
        eq("80107404", Titles.netflixEpisodes(netflix).get("2:2"), "Netflix's id of season 2, episode 2");
        eq("80098733", Titles.netflixEpisodes(netflix).get("1:1"), "Netflix's id of the first episode");
        eq(3, Titles.netflixEpisodes(netflix).size(), "every episode of the page");
        eq(null, Titles.hotstarShowLink("https://hses9-vod-jiol.cdn.hotstar.com/gsvod1/movies-prod-origin1/videos/hotstarint/v3/1271506399/1792304141689/52c00cab.m3u8"), "a film's stream has no show");
        eq("hotstar://content/1260000001", Titles.hotstarShowLink("https://www.hotstar.com/in/shows/bigg-boss-tamil/1260000001/day-22/1271345678"), "a show's web address");

        List<String> q = Titles.queries("bigg boss tamil", "Day 22 - Bigg Boss Tamil");
        eq(Arrays.asList("bigg boss tamil", "Day 22 - Bigg Boss Tamil", "Day 22"), q, "show first, then the title, then its first part; no duplicate of the show");
        eq(Arrays.asList("Game of Thrones: The Long Night", "Game of Thrones", "Game of Thrones: S1 E2 The Long Night"), Titles.queries(null, "Game of Thrones: S1 E2 The Long Night"), "bare title, its part before the colon, the title as it is");
        eq(Arrays.asList("Spider-Man: No Way Home", "Spider-Man"), Titles.queries(null, "Spider-Man: No Way Home"), "a hyphen inside a name is no separator");
        eq(Arrays.asList("Jailer"), Titles.queries(null, "Jailer"), "a plain film: one query");
        eq(Arrays.asList("Episode 5"), Titles.queries(null, "Episode 5"), "only a mark: the title as it is, nothing empty");
        eq(Titles.signature("X", "Y"), Titles.signature("x", "y"), "signature ignores case");

        long now = 1_800_000_000_000L, year = 31_557_600_000L;
        double knight = Titles.searchRank("dark", "The Dark Knight", "The Dark Knight", 34000, 30, now - 18 * year, now);
        double unknown = Titles.searchRank("dark", "Darkling", "Darkling", 0, 0.5, now - 18 * year, now);
        double exact = Titles.searchRank("dark", "Dark", "Dark", 7000, 12, now - 9 * year, now);
        eq(true, knight > unknown, "a famous film passes an unknown one that fits a step better");
        eq(true, exact > knight, "the very name first");
        eq(true, Titles.searchRank("lok", "Lokah", "", 300, 8, now - year / 2, now) > Titles.searchRank("lok", "Lokam", "", 300, 8, now - 10 * year, now), "the new one first among equals");
        eq(true, Titles.searchRank("man", "Spider-Man", "", 100, 5, 0, now) > Titles.searchRank("man", "Human", "", 100, 5, 0, now), "a word after a hyphen counts");
        eq(true, Titles.searchRank("jailer", "Jailer", "ஜெயிலர்", 500, 5, 0, now) == Titles.searchRank("jailer", "ஜெயிலர்", "Jailer", 500, 5, 0, now), "either name fits");
        eq(true, Titles.searchRank("aya", "Ayan", "அயன்", 84, 1.5, now - 17 * year, now) > Titles.searchRank("aya", "Aya", "Aya", 0, 0.3, now - 5 * year, now), "a known film that starts so passes an unknown one named so");
        eq("ayan", Titles.looser("Ayyan"), "a doubled letter");
        eq("vikram", Titles.looser("vickram"), "ck");
        eq("jailer", Titles.looser("jailer"), "nothing to change");
        eq(true, Titles.near("Vrishakarma", "Vrushakarma") && Titles.near("Vrusha Karma", "Vrushakarma") && Titles.near("vrushkarma", "Vrushakarma"), "a letter wrong, a space too many, a letter missing");
        eq(true, Titles.near("darkknight", "The Dark Knight") && Titles.near("dark night rises", "The Dark Knight Rises") && Titles.near("thuglife", "Thug Life"), "spaces and a leading the aside");
        eq(true, Titles.near("ponniyan selvan", "Ponniyin Selvan: Part Two") && Titles.near("lucky baskar", "Lucky Baskhar 2") && Titles.near("maharajah", "Maharaja"), "the words stop before the name does, or after");
        eq(true, Titles.near("money hiest", "Money Heist") && Titles.near("kangua", "Kanguva") && Titles.near("avesham", "Aavesham"), "two slips in a long name, one in a short one");
        eq(false, Titles.near("vrusha karma", "Dharmarakshak Ahilyadevi Holkar ek yug") || Titles.near("kangua", "Kantara") || Titles.near("leo", "Lea") || Titles.near("jailer", "Jawan"), "another name, or too few letters to tell");
        eq(true, Titles.fit("lokesh", "Lokesh Kanagaraj") >= 1 && Titles.fit("kanagaraj", "Lokesh Kanagaraj") >= 1 && Titles.fit("kesh", "Lokesh Kanagaraj") < 1, "a person's first or last name");
        if (failures > 0) {
            System.out.println(failures + " failed");
            System.exit(1);
        }
        for (String t : new String[] {"Dark S2 E3", "S02E03 Dark", "Dark: Season 2, Episode 3", "Dark S2 · E3", "Season 2 Ep. 3"}) {
            int[] e = Titles.episode(t, null);
            if (e == null || e[0] != 2 || e[1] != 3) throw new AssertionError("episode of " + t);
        }
        if (Titles.episode("Episode 3", "Dark") != null) throw new AssertionError("no season: not known");
        if (Titles.episode("Dark S2 E3", "S2 E4") != null) throw new AssertionError("two episodes: not known");
        if (Titles.episode("Dark", "S2 E4")[1] != 4) throw new AssertionError("the subtitle's");
        if (Titles.stremioEpisode("tt0903747:1:2")[1] != 2 || Titles.stremioEpisode("kitsu:12:3") != null || Titles.stremioEpisode("tt1") != null
                || Titles.stremioEpisode("tt1:0:2") != null) throw new AssertionError("stremio's episode ids");
        if (!Titles.isOf("Dark S1 E2", "Dark") || !Titles.isOf("Dark - Secrets", "Dark") || !Titles.isOf("Star Trek: Discovery S1 E2 Battle", "Star Trek: Discovery")
                || !Titles.isOf("Dark", "dark")) throw new AssertionError("this series");
        if (Titles.isOf("Dark Matter S1 E2", "Dark") || Titles.isOf("S1 E2", "Dark") || Titles.isOf("Dark", "") || Titles.isOf(null, "Dark")) throw new AssertionError("not this series");
        System.out.println("TitlesTest: ok");
    }
}
