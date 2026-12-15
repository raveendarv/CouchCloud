package io.freemytv;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/** The on-TV port of tools/recs/features.py and model.py. */
final class ProfileBuilder {
    private static final int MAX_FEATURES = 2000;
    private static final Map<String, String> LANGUAGES = languages();

    private ProfileBuilder() {}

    static final class Entry {
        final String key;
        final double rating;
        final boolean favorite, watchlist;

        Entry(String key, double rating, boolean favorite, boolean watchlist) {
            this.key = key;
            this.rating = rating;
            this.favorite = favorite;
            this.watchlist = watchlist;
        }
    }

    static final class Detail {
        final List<String> features;
        final Map<String, String> names;
        final String language;

        Detail(List<String> features, Map<String, String> names, String language) {
            this.features = features;
            this.names = names;
            this.language = language;
        }
    }

    static final class Result {
        final int version = 1, rated;
        final Profile profile;

        Result(Profile profile, int rated) {
            this.profile = profile;
            this.rated = rated;
        }

        boolean canPublish() { return rated > 0; }
    }

    static List<String> features(Object details, String kind) {
        return detail(details, kind).features;
    }

    static Map<String, String> names(Object details, String kind) {
        return detail(details, kind).names;
    }

    static Detail readDetail(String json, String kind, Consumer<String> warn) {
        try {
            return detail(Releases.json(json), kind);
        } catch (RuntimeException e) {
            warn.accept(e.toString());
            return null;
        }
    }

    static Detail detail(Object details, String kind) {
        Map<?, ?> d = (Map<?, ?>) details;
        List<String> features = new ArrayList<>();
        Map<String, String> names = new LinkedHashMap<>();
        boolean movie = "movie".equals(kind);
        for (Object genre : array(d.get("genres"))) addNamed(features, names, "g:", genre);
        String language = text(d.get("original_language"));
        if (!language.isEmpty()) add(features, names, "l:" + language, LANGUAGES.getOrDefault(language, language));
        String date = text(d.get(movie ? "release_date" : "first_air_date"));
        if (date.length() >= 4 && date.substring(0, 4).chars().allMatch(Character::isDigit)) {
            int decade = Integer.parseInt(date.substring(0, 4)) / 10 * 10;
            add(features, names, "d:" + decade, "the " + decade + "s");
        }
        Map<?, ?> credits = object(d.get("credits"));
        List<?> cast = array(credits.get("cast"));
        for (int i = 0; i < Math.min(5, cast.size()); i++) addNamed(features, names, "c:", cast.get(i));
        if (movie) {
            for (Object person : array(credits.get("crew"))) {
                if ("Director".equals(((Map<?, ?>) person).get("job"))) addNamed(features, names, "dir:", person);
            }
        } else {
            for (Object person : array(d.get("created_by"))) addNamed(features, names, "dir:", person);
        }
        for (Object keyword : array(object(d.get("keywords")).get(movie ? "keywords" : "results"))) {
            addNamed(features, names, "k:", keyword);
        }
        add(features, names, "kind:" + kind, movie ? "movies" : "series");
        return new Detail(features, names, language);
    }

    private static Map<String, String> languages() {
        Map<String, String> out = new HashMap<>();
        out.put("ta", "Tamil");
        out.put("ml", "Malayalam");
        out.put("te", "Telugu");
        out.put("hi", "Hindi");
        out.put("kn", "Kannada");
        out.put("en", "English");
        out.put("ko", "Korean");
        out.put("ja", "Japanese");
        out.put("es", "Spanish");
        out.put("fr", "French");
        out.put("bn", "Bengali");
        out.put("mr", "Marathi");
        return out;
    }

    private static void addNamed(List<String> features, Map<String, String> names, String prefix, Object value) {
        Map<?, ?> v = (Map<?, ?>) value;
        add(features, names, prefix + ((Number) v.get("id")).longValue(), text(v.get("name")));
    }

    private static void add(List<String> features, Map<String, String> names, String key, String name) {
        features.add(key);
        names.put(key, name);
    }

    private static String text(Object value) { return value == null ? "" : (String) value; }
    private static List<?> array(Object value) { return value == null ? Collections.emptyList() : (List<?>) value; }
    private static Map<?, ?> object(Object value) { return value == null ? Collections.emptyMap() : (Map<?, ?>) value; }

    static double titleWeight(Entry e) {
        if (e.rating != 0) {
            if (e.rating <= 0.5) return -0.5;
            double w = Math.max(-1, Math.min(1, (e.rating - 6) / 4));
            return e.favorite ? Math.max(w, 0.75) : w;
        }
        return e.favorite ? 1 : e.watchlist ? 0.5 : 0;
    }

    static Result build(List<Entry> library, Map<String, Detail> details, Map<String, List<String>> corpus, long now) {
        Map<String, Integer> df = new HashMap<>(), support = new HashMap<>(), liked = new HashMap<>();
        Map<String, Double> sums = new LinkedHashMap<>();
        Map<String, String> names = new HashMap<>();
        Set<String> seen = new TreeSet<>(), watchlist = new TreeSet<>();
        int documents = corpus.size(), rated = 0;
        for (List<String> features : corpus.values()) count(df, features);
        for (Entry e : library) {
            if (e.rating > 0 || e.favorite) seen.add(e.key);
            if (e.watchlist) watchlist.add(e.key);
            Detail d = details.get(e.key);
            if (d == null) continue;
            count(df, d.features);
            documents++;
            double w = titleWeight(e);
            if (w == 0) continue;
            rated++;
            for (String f : new HashSet<>(d.features)) {
                sums.merge(f, w, Double::sum);
                support.merge(f, 1, Integer::sum);
            }
            names.putAll(d.names);
            if (!d.language.isEmpty() && w > 0) liked.merge(d.language, 1, Integer::sum);
        }
        watchlist.removeAll(seen);
        int minSupport = rated < 30 ? 1 : 2;
        double scale = 1.0 / Math.sqrt(Math.max(1, rated));
        Map<String, Double> weights = new LinkedHashMap<>();
        List<Double> magnitudes = new ArrayList<>();
        for (Map.Entry<String, Double> entry : sums.entrySet()) {
            String f = entry.getKey();
            if (support.get(f) < minSupport && !general(f)) continue;
            double w = entry.getValue() * scale * (Math.log((documents + 1.0) / (df.get(f) + 1)) + 1);
            weights.put(f, w);
            magnitudes.add(Math.abs(w));
        }
        if (!magnitudes.isEmpty()) {
            Collections.sort(magnitudes);
            int n = magnitudes.size();
            double p95 = magnitudes.get(Math.min(n - 1, (int) (n * 0.95)));
            double normal = p95 == 0 ? 1 : p95;
            weights.replaceAll((f, w) -> round(w / normal, 4));
        }
        List<Map.Entry<String, Double>> top = new ArrayList<>(weights.entrySet());
        top.sort((a, b) -> Double.compare(Math.abs(b.getValue()), Math.abs(a.getValue())));
        Map<String, Double> kept = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(MAX_FEATURES, top.size()); i++) {
            Map.Entry<String, Double> entry = top.get(i);
            kept.put(entry.getKey(), entry.getValue());
        }
        names.keySet().retainAll(kept.keySet());
        Map<String, Double> confidence = new HashMap<>();
        liked.forEach((lang, n) -> confidence.put(lang, round(0.3 + 0.5 * Math.min(1, n / 20.0), 3)));
        confidence.put("*", 0.3);
        return new Result(new Profile(kept, names, seen, watchlist, confidence, now == 0 ? System.currentTimeMillis() : now), rated);
    }

    private static void count(Map<String, Integer> df, List<String> features) {
        for (String f : new HashSet<>(features)) df.merge(f, 1, Integer::sum);
    }

    private static boolean general(String f) {
        return f.startsWith("g:") || f.startsWith("l:") || f.startsWith("d:") || f.startsWith("kind:");
    }

    private static double round(double value, int places) {
        return new BigDecimal(value).setScale(places, RoundingMode.HALF_EVEN).doubleValue();
    }
}
