package io.freemytv;

import java.util.ArrayList;
import java.util.List;

/**
 * The home screen's tabs: each is a family of TMDB queries (original languages, movies and/or series). Which ones show,
 * and in what order, comes from Home Settings on the TV (Prefs "tabs": ids, comma separated) over config.properties
 * "tabs". The ids are what Recs keys its lists by and what the recommendation profile keys its pools by. Tamil, English
 * and Pan-India until someone chooses their languages in Home Settings (Prefs.contentLanguages): then one tab per language.
 */
final class Tabs {
    static final class Tab {
        final String id, label, kind;   // kind: null = movies and series, "movie", "tv"
        final String[] languages;       // TMDB original_language codes
        final boolean pan;              // several languages with a quota, above the pan_india thresholds
        final boolean trending;         // TMDB's trending or top rated titles (the filter panel picks the list and its window), any language
        final boolean other;            // movies and series just out and coming, per language (Recs.fetchOther)
        final boolean watchlist;
        final boolean library;          // your own Jellyfin's newest (MY_LIBRARY)
        final boolean torrents;         // a site's newest films: 1TamilMV's through your Radarr (TORRENTS), YTS's own list (YTS)
        final boolean favorites;        // what you hearted or rated as watched (FAVORITES)
        final boolean language;         // one language's movies and series

        Tab(String id, String label, String kind, boolean pan, boolean trending, boolean other, boolean watchlist, String... languages) {
            this.id = id;
            this.label = label;
            this.kind = kind;
            this.pan = pan;
            this.trending = trending;
            this.other = other;
            this.watchlist = watchlist;
            this.library = id.equals("library");
            this.torrents = id.equals("tmv") || id.equals("yts");
            this.favorites = id.equals("fav");
            this.languages = languages;
            this.language = !pan && !other && languages.length == 1;
        }

        String name() { return watchlist ? JellyfinUser.on() ? Ui.tr("My list") : Ui.tr("Watchlist") : library ? Ui.tr("My library") : language ? Ui.contentLanguage(languages[0])
                : pan ? Ui.tr("Pan-India") : other ? Ui.tr("New & upcoming") : Ui.tr("Trending"); }   // literals: tools/translate.py finds them

        /** Your own titles: shown whole, in their order, never picked, ranked or left out. */
        boolean own() { return watchlist || library || torrents || favorites; }

        String[] kinds() {
            return kind == null ? new String[] {"movie", "tv"} : new String[] {kind};
        }
    }

    private static final Tab TRENDING = new Tab("trending", "Trending", null, false, true, false, false),
            MY_LIST = new Tab("mylist", "My list", null, false, false, false, true);
    static final Tab MY_LIBRARY = new Tab("library", "My library", null, false, false, false, false);   // not a tab on screen: the list MY_LIST shows beside the watchlist
    static final Tab TORRENTS = new Tab("tmv", "TamilRockz", null, false, false, false, false);   // not a tab on screen: the list New & upcoming shows as "TamilRockz"
    static final Tab YTS = new Tab("yts", "YTS", null, false, false, false, false);   // not a tab on screen: the list New & upcoming shows as "YTS"
    static final Tab FAVORITES = new Tab("fav", "Favorites", null, false, false, false, false);   // not a tab on screen: the list My list shows as "Favorites"
    /** Trending, then by language (movies and series: Recs.tabKind), then what the TV's apps lack. */
    private static final Tab[] FIRST = {
        TRENDING, language("ta"), language("en"), pan(Languages.PAN),
        other(java.util.Arrays.asList("en", "ta", "ml", "te", "hi", "kn")), MY_LIST,
    };
    /** The most tabs there can be: a language each, and the six others. */
    static final int MAX = Languages.MAX + 6;

    private static Tab[] chosen;   // the tabs for chosenFor
    private static List<String> chosenFor;

    private Tabs() {}

    private static Tab language(String code) {
        return new Tab(Languages.tab(code), Languages.name(code), null, false, false, false, false, code);
    }

    private static Tab pan(List<String> languages) {
        return new Tab("pan", "Pan-India", null, true, false, false, false, languages.toArray(new String[0]));
    }

    private static Tab other(List<String> languages) {
        return new Tab("other", "New & upcoming", null, false, false, true, false, languages.toArray(new String[0]));
    }

    /** Every tab there is, for the languages chosen. The same objects until the languages change. */
    static synchronized Tab[] all() {
        List<String> languages = Prefs.contentLanguages();
        if (languages == null) return FIRST;
        if (!languages.equals(chosenFor)) {
            List<Tab> out = new ArrayList<>();
            out.add(TRENDING);
            for (String l : languages) out.add(language(l));
            List<String> pan = new ArrayList<>(Languages.PAN);
            pan.retainAll(languages);
            if (!pan.isEmpty()) out.add(pan(pan));
            out.add(other(languages));
            out.add(MY_LIST);
            chosen = out.toArray(new Tab[0]);
            chosenFor = languages;
        }
        return chosen;
    }

    /** The languages this home watches: the ones chosen, else the shown tabs' (Search's filter, and what it puts first). */
    static List<String> languages() {
        List<String> chosen = Prefs.contentLanguages();
        if (chosen != null) return chosen;
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (Tab t : enabled()) java.util.Collections.addAll(out, t.languages);
        return new ArrayList<>(out);
    }

    /** What the languages' editor starts from: the ones chosen, else every one the tabs know, the shown tabs' first. */
    static List<String> editable() {
        List<String> chosen = Prefs.contentLanguages();
        if (chosen != null) return new ArrayList<>(chosen);
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>(languages());
        java.util.Collections.addAll(out, byId("other").languages);
        return new ArrayList<>(out);
    }

    /** The languages a tab's filter offers (My list: the ones of New & upcoming); none on a tab without that filter. */
    static List<String> choices(Tab t) {
        Tab from = t.watchlist ? byId("other") : t;
        return from != null && (from.pan || from.other) ? java.util.Arrays.asList(from.languages) : new ArrayList<>();
    }

    /** Those of `languages` (comma separated) the tab still offers: a filter may be saved before the languages were changed. */
    static String filter(Tab t, String languages) {
        List<String> out = new ArrayList<>(choices(t));
        out.retainAll(java.util.Arrays.asList(languages.split(",")));
        return String.join(",", out);
    }

    static Tab byId(String id) {
        if (id.equals(MY_LIBRARY.id)) return MY_LIBRARY;
        if (id.equals(TORRENTS.id)) return TORRENTS;
        if (id.equals(YTS.id)) return YTS;
        for (Tab t : all()) if (t.id.equals(id)) return t;
        return null;
    }

    /** The ids in `csv`, trimmed, known, without repeats (ids of tabs that are gone, "series" and "en-tv", are dropped). */
    static List<String> ids(String csv) {
        List<String> out = new ArrayList<>();
        for (String s : csv.split(",")) {
            String id = s.trim().toLowerCase(java.util.Locale.ROOT);
            if (id.equals("ml")) id = "pan";   // Malayalam joined the Pan-India tab (its language filter)
            if (byId(id) != null && !out.contains(id)) out.add(id);
        }
        return out;
    }

    /** The tabs there are to show. */
    static List<Tab> offered() { return new ArrayList<>(java.util.Arrays.asList(all())); }

    /** The lists behind the tabs on the home screen: theirs, and your Jellyfin's right after the watchlist. */
    static List<Tab> sources() {
        List<Tab> out = enabled();
        int at = out.indexOf(MY_LIST);
        if (at >= 0 && JellyfinUser.on()) out.add(at + 1, MY_LIBRARY);
        if (at >= 0) out.add(at + 1, FAVORITES);
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i).other && Recs.radarrSetUp()) {
                out.add(i + 1, TORRENTS);
                out.add(i + 2, YTS);
                break;
            }
        }
        return out;
    }

    /** Those of `ids` that are offered (the setting keeps the others). */
    static List<String> shown(List<String> ids) {
        List<String> out = new ArrayList<>();
        for (String id : ids) if (offered().contains(byId(id))) out.add(id);
        return out;
    }

    /** The tabs on the home screen, in order; never empty (the first built-in tab when the setting names none). */
    static List<Tab> enabled() {
        List<Tab> out = new ArrayList<>();
        for (String id : shown(ids(Prefs.tabs()))) out.add(byId(id));
        if (out.isEmpty()) out.add(TRENDING);
        return out;
    }
}
