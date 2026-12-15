package io.freemytv;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ProfileBuilderTest {
    private static void eq(Object want, Object got, String what) {
        if (!want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static void close(double want, double got, double tolerance, String what) {
        if (!(Math.abs(want - got) <= tolerance)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    private static void numbers(Object expected, Map<String, Double> got, double tolerance, String what) {
        Map<?, ?> want = (Map<?, ?>) expected;
        eq(want.keySet(), got.keySet(), what + " keys");
        for (String key : got.keySet()) close((Double) want.get(key), got.get(key), tolerance, what + " " + key);
    }

    private static Object read(Path path) throws Exception {
        return Releases.json(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    private static void parity(Map<?, ?> fixture, Map<?, ?> expected) {
        List<ProfileBuilder.Entry> library = new ArrayList<>();
        for (Object value : (List<?>) fixture.get("library")) {
            Map<?, ?> row = (Map<?, ?>) value;
            Number rating = (Number) row.get("rating");
            library.add(new ProfileBuilder.Entry((String) row.get("key"), rating == null ? 0 : rating.doubleValue(),
                    Boolean.TRUE.equals(row.get("favorite")), Boolean.TRUE.equals(row.get("watchlist"))));
        }
        Map<String, ProfileBuilder.Detail> details = new LinkedHashMap<>();
        ((Map<?, ?>) fixture.get("details")).forEach((key, raw) -> {
            String k = (String) key;
            details.put(k, ProfileBuilder.detail(raw, k.substring(0, k.indexOf(':'))));
        });
        Map<String, List<String>> corpus = new LinkedHashMap<>();
        ((Map<?, ?>) fixture.get("corpus")).forEach((key, raw) -> {
            String k = (String) key;
            corpus.put(k, ProfileBuilder.features(raw, k.substring(0, k.indexOf(':'))));
        });
        ProfileBuilder.Result built = ProfileBuilder.build(library, details, corpus, ((Number) fixture.get("now")).longValue());
        Profile p = built.profile;
        eq(true, built.canPublish(), "fixtures have enough evidence to publish");
        eq(((Number) expected.get("version")).intValue(), built.version, "version");
        eq(((Number) expected.get("built")).longValue(), p.builtAt, "built");
        eq(((Number) expected.get("rated")).intValue(), built.rated, "rated");
        numbers(expected.get("weights"), p.weights, 0.00015, "weights");
        eq(expected.get("names"), p.names, "names");
        eq(expected.get("seen"), new ArrayList<>(p.seen), "seen (sorted)");
        eq(expected.get("watchlist"), new ArrayList<>(p.watchlist), "watchlist (sorted)");
        numbers(expected.get("confidence"), p.confidence, 0.0011, "confidence");
    }

    private static void cutoff() {
        List<ProfileBuilder.Entry> library = new ArrayList<>();
        Map<String, ProfileBuilder.Detail> details = new LinkedHashMap<>();
        for (int i = 1; i <= 2001; i++) {
            String key = "movie:" + i, feature = "g:" + i;
            library.add(new ProfileBuilder.Entry(key, 6 + i / 1000.0, false, false));
            details.put(key, new ProfileBuilder.Detail(Collections.singletonList(feature), Collections.singletonMap(feature, key), ""));
        }
        Profile p = ProfileBuilder.build(library, details, Collections.emptyMap(), 1L).profile;
        eq(2000, p.weights.size(), "feature budget");
        eq(2000, p.names.size(), "names kept with the selected features");
        eq(false, p.weights.containsKey("g:1"), "weakest feature cut");
        eq(true, p.weights.containsKey("g:2"), "next feature kept");
        eq("g:2001", p.weights.keySet().iterator().next(), "strongest first");
    }

    private static void noEvidenceDoesNotPublish() {
        ProfileBuilder.Result empty = ProfileBuilder.build(Collections.emptyList(), Collections.emptyMap(),
                Collections.emptyMap(), 1L);
        eq(false, empty.canPublish(), "no account titles: do not publish");
        ProfileBuilder.Result missing = ProfileBuilder.build(Collections.singletonList(new ProfileBuilder.Entry("movie:1", 10, false, false)),
                Collections.emptyMap(), Collections.emptyMap(), 1L);
        eq(false, missing.canPublish(), "a rating without details cannot replace a profile");
    }

    private static void titleWeights() {
        double[] ratings = {10, 8, 7, 6, 4, 2, 0.5, 0, 7, 0, 0};
        List<Double> expected = Arrays.asList(1.0, 0.5, 0.25, 0.0, -0.5, -1.0, -0.5, 1.0, 0.75, 0.5, 0.0);
        for (int i = 0; i < ratings.length; i++) {
            ProfileBuilder.Entry e = new ProfileBuilder.Entry("movie:1", ratings[i], i == 7 || i == 8, i == 9);
            close(expected.get(i), ProfileBuilder.titleWeight(e), 0, "title weight " + i);
        }
    }

    private static void unreadableDetailDoesNotStopTheNextTitle() {
        List<String> warnings = new ArrayList<>();
        ProfileBuilder.Detail broken = ProfileBuilder.readDetail("{\"genres\":[{\"name\":\"x\"}]}", "movie", warnings::add);
        eq(true, broken == null, "unreadable detail skipped");
        eq(1, warnings.size(), "unreadable detail logged once");
        ProfileBuilder.Detail next = ProfileBuilder.readDetail("{\"original_language\":\"ta\"}", "tv", warnings::add);
        eq(Arrays.asList("l:ta", "kind:tv"), next.features, "the next title is usable");
        eq(1, warnings.size(), "valid detail not logged as unreadable");
    }

    public static void main(String[] args) throws Exception {
        Path folder = Paths.get(args[0]);
        List<?> fixtures = (List<?>) read(folder.resolve("taste-fixture.json"));
        List<?> expected = (List<?>) read(folder.resolve("taste-expected.json"));
        eq(2, fixtures.size(), "both support thresholds");
        for (int i = 0; i < fixtures.size(); i++) parity((Map<?, ?>) fixtures.get(i), (Map<?, ?>) expected.get(i));
        titleWeights();
        noEvidenceDoesNotPublish();
        unreadableDetailDoesNotStopTheNextTitle();
        cutoff();
        System.out.println("ProfileBuilderTest: ok");
    }
}
