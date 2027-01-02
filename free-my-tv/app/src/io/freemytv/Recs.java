package io.freemytv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Home screen picks ("This morning / afternoon / tonight"): what's trending this week plus recent releases, only from
 * the streaming apps installed on the TV (Netflix, Prime Video, Disney+, Max, Apple TV, Okko, Hulu, Paramount+, Peacock,
 * Globoplay...), via TMDB (an open movie database that knows what streams where in each country). Three per hour.
 * "Watch" opens the service's app.
 *
 * Each person uses their own free TMDB key (config.properties "tmdb_key", built into the app). It never goes to the log.
 */
final class Recs {
    static final class Pick {
        int id;
        String kind;            // "movie" or "tv"
        String title, backdrop, meta = "", app, pkg;
        String langMeta, langMetaOf;   // the home card's line (year, language, `meta`), and the `meta` it was made from (not saved)
        int langMetaAt;
        long langMetaWhen;
        boolean langMetaMixed;
        /** A film of the TamilRock list: "Tamil, Telugu|WEB-DL|1080p, 720p" (its posts' languages, best copy's source, sizes), and when it was posted. */
        String torrent = "";
        long postedAt;
        /** A TamilRock film's copy (Releases.CAM, HD or BLURAY), "" when its posts don't say. */
        String copy() {
            String[] parts = torrent.split("\\|", -1);
            return parts.length > 1 ? Releases.grade(parts[1]) : "";
        }

        /**
         * The quality filter's choices (`copies`) fit this film. They are of two kinds, where the copy is from (CAM, HD,
         * BluRay) and its size ("4K"): one of each kind chosen must be the film's, so BluRay with 4K is a 4K disc copy.
         */
        boolean hasCopy(List<String> copies) {
            String[] parts = torrent.split("\\|", -1);
            List<String> sizes = new ArrayList<>(Arrays.asList(Releases.YTS_SIZES)), from = new ArrayList<>(copies);
            sizes.retainAll(copies);
            from.removeAll(sizes);
            from.remove("");
            return (from.isEmpty() || from.contains(copy()))
                    && (sizes.isEmpty() || (parts.length > 2 && !Collections.disjoint(sizes, Arrays.asList(parts[2].split(", ")))));
        }

        String feedLine, feedSource;   // the home card's line made of those, and the copy's name in it (not saved)
        long feedLineAt;
        int feedLineGen;
        String link;            // opens the title in its app (JustWatch, Watchmode), or null: the app's home
        /** The title's other services on the TV ({app, pkg}), and their links (app → link, "" = none): "Watch on" picks one. */
        List<String[]> alts = new ArrayList<>();
        Map<String, String> altLinks = new HashMap<>();

        /** The package of one of its services (the first, or an alternative). */
        String pkgOf(String app) {
            if (app == null || app.equals(this.app)) return pkg;
            for (String[] a : alts) if (a[0].equals(app)) return a[1];
            return pkg;
        }

        /** The link on one of its services, or null. */
        String linkOf(String app) {
            if (app == null || app.equals(this.app)) return link;
            String l = altLinks.get(app);
            return l == null || l.isEmpty() ? null : l;
        }
        volatile boolean detailed;
        String lang = "";       // TMDB original_language ("ta", "hi"...)
        // For the Scorer (from the details: genres, cast, crew, keywords), and its verdict.
        List<String> features = new ArrayList<>();
        String firstGenre = "", leadActor = "", reason = "";
        String src = "", why = "";   // Rows.POPULAR, TOP or REC, and a REC's reason ("Because you rated Vikram 8/10")
        double popularity;
        long releasedAt;
        double rank;   // a search result's place (Titles.searchRank); not saved
        boolean named;   // its name (or its person's) fits the words searched
        int votes;      // TMDB's count of votes, as a search found it; not saved
        /** TMDB's user score (vote_average, 0 to 10; 0 = none yet) and its text for the card ("7.8", by its logo; made once). */
        double score;
        String scoreText = "";
        /** JustWatch's ratings, as it shows them: IMDb score and votes, Rotten Tomatoes' meter, JustWatch's own (0 to 100). */
        double imdb;
        int imdbVotes, tomato, jw;
        boolean certifiedFresh;
        String imdbText = "", tomatoText = "";   // for the card, by their logos ("7.4", "92%"), made once
        String starText = "";   // a card without the focus: "★ 7.4", IMDb's score, else TMDB's
        /** For the info page: the synopsis, the director (or the series' creators), the top cast, every genre, the age rating. */
        String overview = "", director = "", cast = "", genres = "", certification = "", length = "";   // length: "2h 5m", "3 seasons"
        /** A title of the Favorites list, as fitting() last found it: hearted, your rating (0: none), when it joined (Outbox.addedAt). */
        boolean fav;
        int myRating;
        long addedAt;
        String window = "";     // Trending tab: "day", "week" or "day,week" (the windows the title is trending in)
        int year;
        String trailer;         // the YouTube key of the trailer (TMDB /videos), or null
        String imdbId;          // IMDb's id ("tt…", TMDB external_ids), what Stremio opens a title by; null without one
        String verdict;         // your verdict on it (Feedback), looked up by the home screen; not saved here
        java.io.File photo;     // one of your own photos (Photos): no title, no caption
        String jellyfin;        // My library: its item in your Jellyfin. One TMDB doesn't know has an id below 0
        String elsewhere;       // the service it streams on (subscription, free or with ads) when none of the TV's apps has it
        String rentOn;          // the store it can be rented or bought from, when it streams nowhere (the Others tab says "Rent on …")
        boolean other;          // New & upcoming tab: not out yet (window = SOON); the card opens the info page
        long inCinemas, streamingAt;   // the movie's theatrical and digital release dates in the region (TMDB release_dates), 0 = unknown

        /** Not out yet: on the Upcoming side, or (a search result, a title of "More like this") with a release date still ahead. */
        boolean upcoming() { return (other && SOON.equals(window)) || releasedAt > System.currentTimeMillis(); }
        boolean art;            // the backdrop is key art with the title on it: the wide card shows all of it, not a cut around faces
        String logo;            // TMDB's title logo, laid over the wide card when the backdrop has no title on it (non-English titles)
        String poster;          // TMDB's poster: the narrow card's picture (made for that shape); in Search, the picture of a title without a backdrop

        void setScore(double value) {
            score = value;
            scoreText = value > 0 ? String.format(Ui.locale(), "%.1f", value) : "";
            star();
        }

        void setRatings(double imdbScore, int votes, int tomatoMeter, boolean fresh, int jwRating) {
            imdb = imdbScore;
            imdbVotes = votes;
            tomato = tomatoMeter;
            certifiedFresh = fresh;
            jw = jwRating;
            imdbText = imdb > 0 ? String.format(Ui.locale(), "%.1f", imdb) : "";
            tomatoText = tomato > 0 ? tomato + "%" : "";
            star();
        }

        private void star() {
            String n = imdbText.isEmpty() ? scoreText : imdbText;
            starText = n.isEmpty() ? "" : "\u2605 " + n;
        }

        /** "12K" or "1.2M": the IMDb votes, short, for the info page. */
        String votesText() {
            if (imdbVotes <= 0) return "";
            if (imdbVotes >= 1_000_000) return String.format(Ui.locale(), "%.1fM", imdbVotes / 1e6);
            if (imdbVotes >= 10_000) return (imdbVotes / 1000) + "K";
            if (imdbVotes >= 1000) return String.format(Ui.locale(), "%.1fK", imdbVotes / 1e3);
            return String.valueOf(imdbVotes);
        }
    }

    interface Listener { void onRecs(); }

    private static final String API = "https://api.themoviedb.org/3";
    /** The backdrops: on a 720p UI, TMDB's 1280-wide copy shows the same and is lighter to download and decode. */
    private static final String IMAGES = Backdrop.W <= 1280 ? "w1280" : "original";
    /** TMDB's Animation genre (movies and shows: cartoons and anime), left out with hide_animation=true. */
    private static final int ANIMATION = 16;
    /** A set of cards: what a tab's row starts with, and grows by. */
    static final int CARDS = 6;
    /** Titles a tab's list holds when it is fetched (the rows read deeper as they grow: deeper()). */
    private static final int LIST_SIZE = 6 * CARDS;
    /** Votes a series needs on TMDB to be listed (movies need 10): Indian series on JioHotstar rarely reach 10. */
    private static final int SERIES_MIN_VOTES = 3;
    private static final long LIST_EVERY = 6 * 3600_000L;
    /** Bump when what is saved for each title changes (the saved list is discarded and fetched again). */
    private static final int CACHE_VERSION = 24;   // 24: a featurette stands in for a trailer; 23: key art is marked, a title without it keeps its logo; 22: the poster is kept, for the narrow card; 21: a non-English title takes its key art with the title on it; 20: the most voted picture only when clearly the favourite (19: the most voted; 18: TMDB's primary again)
    /** Your TMDB account's token (a v4 user access token), in files/recs, put there by tools/recs/recs.py token. */
    static final String TOKEN_FILE = Account.TOKEN_FILE;
    private static final int MANHA = 0, TARDE = 1, NOITE = 2;
    /** Service name on TMDB (part of the name, lowercase) → TV app (HomeApps key, package). */
    private static final String[][] SERVICES = {
        {"netflix", "netflix", "com.netflix.ninja"},
        {"prime video", "prime", "com.amazon.amazonvideo.livingroom"},
        {"prime video", "prime", "com.amazon.firebat"},
        {"prime video", "prime", "com.amazon.avod"},
        {"disney", "disney", "com.disney.disneyplus"},
        {"hulu", "hulu", "com.hulu.livingroomplus"},
        {"hulu", "hulu", "com.hulu.plus"},
        {"paramount", "paramount", "com.cbs.ott"},
        {"peacock", "peacock", "com.peacocktv.peacockandroid"},
        {"peacock", "peacock", "com.peacock.peacockfiretv"},
        {"globoplay", "globoplay", "com.globo.globotv"},
        {"max", "max", "com.wbd.stream"},
        {"max", "max", "com.hbo.hbonow"},
        {"apple tv", "appletv", "com.apple.atve.androidtv.appletv"},
        {"apple tv", "appletv", "com.apple.atve.sony.appletv"},   // Sony's own build
        {"apple tv", "appletv", "com.apple.atve.amazon.appletv"},
        {"hotstar", "hotstar", "in.startv.hotstar"},   // TMDB: "JioHotstar" (earlier "Disney Plus Hotstar")
        {"zee5", "zee5", "com.graymatrix.did"},        // India: TMDB "Zee5" (232)
        {"sony liv", "sonyliv", "com.sonyliv"},        // India: TMDB "Sony Liv" (237)
        {"sun nxt", "sunnxt", "com.suntv.sunnxt"},     // India: TMDB "Sun Nxt" (309)
        {"aha", "aha", "ahaflix.tv"},                  // India (Telugu, Tamil): TMDB "aha" (532)
        {"okko", "okko", "ru.more.play"},
        {"crunchyroll", "crunchyroll", "com.crunchyroll.crunchyroid"},
        {"oneplay", "oneplay", "net.cme.voyo.cz.tvapp"},    // Czechia: Voyo and O2 TV became Oneplay, same app
    };
    static final Map<String, String> SERVICE_NAME = new HashMap<>();
    static {
        SERVICE_NAME.put("netflix", "Netflix");
        SERVICE_NAME.put("prime", "Prime Video");
        SERVICE_NAME.put("disney", "Disney+");
        SERVICE_NAME.put("hulu", "Hulu");
        SERVICE_NAME.put("paramount", "Paramount+");
        SERVICE_NAME.put("peacock", "Peacock");
        SERVICE_NAME.put("globoplay", "Globoplay");
        SERVICE_NAME.put("max", "Max");
        SERVICE_NAME.put("appletv", "Apple TV");
        SERVICE_NAME.put("hotstar", "JioHotstar");
        SERVICE_NAME.put("zee5", "ZEE5");
        SERVICE_NAME.put("sonyliv", "SonyLIV");
        SERVICE_NAME.put("sunnxt", "Sun NXT");
        SERVICE_NAME.put("aha", "aha");
        SERVICE_NAME.put("okko", "Okko");
        SERVICE_NAME.put("crunchyroll", "Crunchyroll");
        SERVICE_NAME.put("oneplay", "Oneplay");
    }
    /** The errors the settings say in words: TMDB lists none of the TV's apps in your region, or the TV has none we know. */
    static final String NO_APPS = "none of the TV's streaming services are on TMDB";
    static final String NO_KNOWN_APPS = "none of the TV's streaming apps can give picks";

    private static Recs instance;

    static synchronized Recs get(Context c) {
        if (instance == null) instance = new Recs(c.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SharedPreferences cache;
    private final ExecutorService io = Ui.background(1);
    /** The cards' images, apart from the lists and details: a long fetch (Trending details dozens of titles) mustn't leave the cards gray. */
    private final ExecutorService imageIo = Ui.background(1);
    /** Details of several titles at once: TMDB answers each in about 0.7 s, so one after another a tab's six took 5 s. */
    private final ExecutorService detailIo = Ui.background(4);
    private final ProfileJob profileJob = new ProfileJob();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    /** Every tab's, this hour, built and ready to draw. Access order: what the screen draws (asked for on every frame) is never the one evicted. */
    private final Map<String, Backdrop> images = new LinkedHashMap<>(64, 0.75f, true);
    private final java.util.Set<String> pending = new java.util.HashSet<>();
    /** One list per tab (Tabs.Tab id), up to 24 titles each, and when each was fetched. */
    private final Map<String, List<Pick>> lists = new ConcurrentHashMap<>();
    private final Map<String, Long> listAts = new ConcurrentHashMap<>();
    /** When each list was really fetched in this process (listAts carries the 10 min per tab offset): for the thin-tab refetch. */
    private final Map<String, Long> fetchedAt = new ConcurrentHashMap<>();
    /** With a profile: each tab's list ranked by the Scorer (the seen and the hidden left out), best first. */
    private final Map<String, List<Pick>> ranked = new ConcurrentHashMap<>();
    /** The tab on screen (HomeView says): its cards are the last to go when memory runs out. */
    private volatile Tabs.Tab current;
    private volatile long rankedStamp = -1;
    private volatile int period = -1;
    private volatile boolean fetching;
    /** A failed personal side keeps its old list and retries independently of the other tabs. */
    private final Map<String, Long> myListFailedAt = new ConcurrentHashMap<>();
    private volatile String error = "";
    private volatile boolean light;     // light design: builds only the cards (all three tabs' cards fit in memory)
    private volatile long failedAt, keyStamp, linkRetryAt;
    /**
     * What failed lately ("d:" + key: details, "i:" + path: an image, "t:" + path: a thumb) and when: not asked again
     * for a while, since one title TMDB won't serve would otherwise cost a request every 15 s tick (or every drawn frame,
     * for a card's image) and hold the io thread.
     */
    private final Map<String, Long> failed = new ConcurrentHashMap<>();
    /** This hour's cards (wanted) wait the short one: a card without details has no app to open and no genre line. */
    private static final long DETAILS_WAIT = 10 * 60_000L, IMAGE_WAIT = 60_000L, WANTED_WAIT = 60_000L;

    private boolean failedLately(String what, long wait) {
        Long at = failed.get(what);
        if (at == null) return false;
        long since = System.currentTimeMillis() - at;
        if (since >= 0 && since < wait) return true;
        failed.remove(what);
        return false;
    }

    /** A key or address changed on the TV: what the old one refused, failed or found is asked again (sourceStamp sees TMDB's key). */
    void keysChanged(int service) {
        failed.clear();
        failedAt = linkRetryAt = 0;
        error = "";
        //noinspection ResultOfMethodCallIgnored
        new File(People.dir(context), "recs-status.json").delete();   // the settings screen: "Fetching titles…", not the old error
        if (service == Services.JELLYFIN) {
            myListFailedAt.remove(LIBRARY);
            listAts.remove(LIBRARY);
        } else if (service == Services.RADARR) {
            radarrUp = false;   // HomeView asks as soon as it shows
            myListFailedAt.clear();
        } else if (service == Services.WATCHMODE) {   // the titles without a page of their own are looked up with the new key
            SharedPreferences.Editor e = cache.edit().remove("wm:refused");
            for (Map.Entry<String, ?> old : cache.getAll().entrySet()) if (old.getKey().startsWith("lk:") && "".equals(old.getValue())) e.remove(old.getKey());
            e.apply();
        } else if (service == Services.ACCOUNT) {
            myListFailedAt.clear();
            syncSoon();
        }
    }

    /**
     * Another country (picked on the TV, or built in): the titles' services, links, ages and dates were the old one's, so
     * the lists, rows and links go. What you rated, what was shown and the pictures stay.
     */
    private void checkRegion() {
        String now = Prefs.region(), before = cache.getString("region", null);
        if (now.equals(before)) return;
        SharedPreferences.Editor e = cache.edit().putString("region", now);
        if (before != null) {   // not the first start with this version: its lists were made for the region it was built with
            for (String k : cache.getAll().keySet()) if (k.matches("lists|(row|lk|jwn|sc|listAt):.*")) e.remove(k);
            lists.clear();
            listAts.clear();
            fetchedAt.clear();
            ranked.clear();
            synchronized (rowLock) { rows.clear(); }
            synchronized (episodeLinks) { episodeLinks.clear(); }
            synchronized (related) { related.clear(); }
            dry.clear();
            low.clear();
            failed.clear();
            linkRetryAt = failedAt = 0;
        }
        e.apply();
    }

    /** Other languages to watch: the rows that mix them start over, so a new one shows now and not an hour from now. */
    private void checkLanguages() {
        if (!searchLang.isEmpty() && !Tabs.languages().contains(searchLang)) searchLang = "";
        List<String> chosen = Prefs.contentLanguages();
        String now = chosen == null ? "" : String.join(",", chosen);
        if (now.equals(cache.getString("languages", ""))) return;
        SharedPreferences.Editor e = cache.edit().putString("languages", now);
        for (String k : cache.getAll().keySet()) if (k.startsWith("row:other|")) e.remove(k);
        e.apply();
        synchronized (rowLock) { rows.keySet().removeIf(k -> k.startsWith("other|")); }
    }

    private volatile String fetchedLanguage = "";   // language used for the saved titles, genres and texts

    /**
     * The picture chosen for a title (keyArt or bestBackdrop, once its details came), kept by title: one that comes back in a
     * new set or a refetched list starts with it, not with TMDB's default picture it would swap away from later.
     */
    private static final Map<String, String> CHOSEN = new java.util.LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 600; }
    };

    private static String chosen(String kind, int id, String fallback) {
        synchronized (CHOSEN) {
            String c = CHOSEN.get(kind + ":" + id);
            return c != null ? c : fallback;
        }
    }

    private void choose(Pick p) {
        if (p.backdrop == null || Jellyfin.isImage(p.backdrop)) return;   // Jellyfin's is for its own tab
        String json;
        synchronized (CHOSEN) {
            if (p.backdrop.equals(CHOSEN.put(p.kind + ":" + p.id, p.backdrop))) return;
            json = new JSONObject(CHOSEN).toString();
        }
        cache.edit().putString("chosen", json).apply();
    }

    private Recs(Context c) {
        context = c;
        cache = c.getSharedPreferences(People.prefs("recs"), Context.MODE_PRIVATE);
        searchKind = cache.getString("searchKind", "movie");
        int kids = Kids.on() ? People.me().stamp().hashCode() | 1 : 0;   // what is saved was chosen for this age and these apps
        if (cache.getInt("version", 0) != CACHE_VERSION || cache.getInt("kids", 0) != kids) cache.edit().clear().putInt("version", CACHE_VERSION).putInt("kids", kids).apply();
        try {
            JSONObject saved = new JSONObject(cache.getString("chosen", "{}"));
            synchronized (CHOSEN) {
                for (java.util.Iterator<String> it = saved.keys(); it.hasNext(); ) {
                    String k = it.next();
                    CHOSEN.put(k, saved.getString(k));
                }
            }
        } catch (Exception ignored) {   // unreadable: the pictures are chosen again as details come
        }
        try {
            String saved = cache.getString("lists", null);
            if (saved != null) {
                JSONObject all = new JSONObject(saved);
                for (java.util.Iterator<String> it = all.keys(); it.hasNext(); ) {
                    String id = it.next();
                    if (Tabs.byId(id) == null) continue;   // a tab that's gone (Series, Recently downloaded)
                    lists.put(id, parse(all.getJSONArray(id)));
                    listAts.put(id, cache.getLong("listAt:" + id, 0));
                }
            }
        } catch (Exception e) {
            AppLog.w("reading cached recommendation lists: " + e.getClass().getSimpleName());
        }
        try {
            // Format markers: a list whose shape changed is dropped and fetched again. The drop is saved at once with the
            // marker: saved only by the next successful fetch, an offline start would have kept the old list under a new marker.
            boolean dropped = false;
            if (cache.getInt("trendingFormat", 0) != 1) {   // the Trending list gained its month window: fetched again, alone
                lists.remove("trending");
                listAts.remove("trending");
                cache.edit().putInt("trendingFormat", 1).apply();
                dropped = true;
            }
            if (cache.getInt("kindFormat", 0) != 2) {   // series need 3 votes now (10 left JioHotstar's Tamil shows out): fetched again
                for (String id : new String[] {"ta", "en-movie", "series"}) {
                    lists.remove(id);
                    listAts.remove(id);
                }
                cache.edit().putInt("kindFormat", 2).apply();
                dropped = true;
            }
            int otherFormat = cache.getInt("otherFormat", 0);
            if (otherFormat < 4) {   // it had the watchlist and the downloads as sides (3), then movies alone (4): fetched again
                lists.remove("other");
                listAts.remove("other");
                String when = savedWhen();
                cache.edit().putInt("otherFormat", 4).putString("otherWhen", when.equals(OUT) || when.equals(SOON) ? when : "").apply();
                dropped = true;
            }
            period = cache.getInt("period", -1);
            fetchedLanguage = cache.getString("language", cache.getBoolean("english", false) ? "en" : "pt");
            keyStamp = cache.getLong("keyStamp", 0);
            if (dropped) save();
        } catch (Exception e) {
            AppLog.w("updating recommendation cache format: " + e.getClass().getSimpleName());
        }
        io.execute(this::rankAll);   // the saved lists, in the profile's order, before the first refresh
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    static boolean hasKey(Context c) {
        return !Keys.tmdb().isEmpty();
    }

    /** Last fetch, for the settings screen: {count, error, at}. Written by the home screen (another process). */
    static JSONObject status(Context c) {
        File f = new File(People.dir(c), "recs-status.json");
        if (!f.exists() || !hasKey(c)) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            return new JSONObject(read(in));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void writeStatus() {
        // Written whole, then renamed: the settings screen (another process) may read it at any moment.
        File f = new File(People.dir(context), "recs-status.json"), part = new File(f.getPath() + ".part");
        try {
            Profile profile = ProfileStore.get(context);
            JSONObject perTab = new JSONObject();
            for (Tabs.Tab t : Tabs.sources()) {
                List<Pick> list = lists.get(t.id);
                perTab.put(t.id, list == null ? 0 : list.size());
            }
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(new JSONObject().put("count", all().size()).put("tabs", perTab).put("error", error)
                        .put("profile", profile.isEmpty() ? 0 : profile.builtAt).put("account", Account.status(context)).put("at", System.currentTimeMillis())
                        .toString().getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            part.renameTo(f);
        } catch (Exception ignored) {
        }
    }

    String error() { return error; }

    /** The refresh is running (the home screen shows placeholder cards for a tab that has nothing yet). */
    boolean fetching() { return fetching; }

    /** The watchlist side has been fetched, whatever it holds. */
    boolean watchlistFetched() { return Rows.showEmptyWatchlist(lists.get("mylist"), myListFailedAt.containsKey("mylist")); }

    static String periodLabel() {
        int p = period(System.currentTimeMillis());
        return p == MANHA ? Ui.tr("THIS MORNING") : p == TARDE ? Ui.tr("THIS AFTERNOON") : Ui.tr("TONIGHT");
    }

    private static int period(long now) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        return hour >= 5 && hour < 12 ? MANHA : hour >= 12 && hour < 18 ? TARDE : NOITE;
    }

    /** Every tab's list, one after the other (the screensaver, the status, the cache). */
    /** The title one of our links opens (JustWatch's deep link, "hotstar://content/<id>"), or null: Continue Watching's cards. */
    Pick pickByLink(String link) {
        if (link == null || link.isEmpty()) return null;
        for (Pick p : all()) {
            if (link.equals(p.link)) return p;
            for (String l : p.altLinks.values()) if (link.equals(l)) return p;
        }
        return null;
    }

    /** The title of a key ("movie:603"): from the rows when it is in one, else from TMDB; null when it can't be had. Off the UI thread. */
    Pick pick(String key) {
        for (Pick p : all()) if (key.equals(key(p))) return p;
        int colon = key.indexOf(':');
        if (colon <= 0) return null;
        String kind = key.substring(0, colon);
        try {
            List<Pick> one = new ArrayList<>();
            add(one, get("/" + kind + "/" + key.substring(colon + 1) + "?language=" + lang()), kind, "", false, java.util.Collections.<String>emptySet());
            return one.isEmpty() ? null : one.get(0);
        } catch (Exception e) {
            AppLog.w("pick " + key + ": " + e.getMessage());
            return null;
        }
    }

    private List<Pick> all() {
        List<Pick> out = new ArrayList<>();
        List<Tabs.Tab> from = Tabs.offered();
        from.add(Tabs.MY_LIBRARY);
        for (Tabs.Tab t : from) {
            List<Pick> l = lists.get(t.id);
            if (l != null) for (Pick p : l) if (p.id > 0 && Kids.may(p)) out.add(p);   // one only Jellyfin knows stays in its tab: not on the screensaver, nor in the profile
        }
        return out;
    }

    Map<String, List<String>> detailedFeatures() {
        Map<String, List<String>> corpus = new LinkedHashMap<>();
        for (Pick p : all()) if (p.detailed) corpus.put(key(p), new ArrayList<>(p.features));
        return corpus;
    }

    /** This hour's picks of the first tab (the first is the featured one). */
    List<Pick> now() {
        List<Tabs.Tab> tabs = Tabs.enabled();
        return now(tabs.get(0));
    }

    /** Titles a row can hold: past that, OK on the tab (a new row) is the way on. */
    private static final int ROW_MAX = 120, POOL_MAX = 300;
    private static final long HOUR = 3600_000L, DRY_WAIT = 30 * 60_000L, NEW_FOR = 21 * 86_400_000L;
    private final Object rowLock = new Object(), listLock = new Object();
    /** Each tab's row as built so far, by rowKey (the tab and its choices). Guarded by rowLock. */
    private final Map<String, List<Pick>> rows = new HashMap<>();
    /** The rows being extended, and the ones that found nothing more (and when). */
    private final Set<String> extending = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> dry = new ConcurrentHashMap<>();
    /** Titles found below the floor (Rows.good): not offered again. */
    private final Set<String> low = ConcurrentHashMap.newKeySet();
    /** Page counters of the Trending and New & upcoming rows (their lists are fetched whole again every 6 hours). */
    private final Map<String, Integer> depths = new ConcurrentHashMap<>();
    /** A row's next cards, apart from the 6-hour refresh (which can take a minute on `io`). */
    private final ExecutorService rowIo = Ui.background(1);
    /** Title key → when it was last on screen in a row of the TV (kept three months). Guarded by rowLock. */
    private final Map<String, Long> shownAt = new HashMap<>();
    /** Title key → how many times it came back after its rest (Rows.away rests it longer each time). Guarded by rowLock. */
    private final Map<String, Integer> comebacks = new HashMap<>();
    private boolean shownLoaded;

    /**
     * A tab's row of cards, as far as it has been built: it starts with CARDS titles you weren't shown lately (new and
     * popular, in the profile's order) and grows by CARDS at a time (more()). It stays as it is until fresh() or an hour
     * away from the home screen (back()); a title you rated leaves it. Your watchlist and library: the whole list.
     */
    List<Pick> now(Tabs.Tab tab) {
        if (!hasKey(context) || tab == null) return new ArrayList<>();
        List<Pick> pool = candidates(tab);
        if (pool.isEmpty() || tab.own() || side(tab) != null) return pool;
        String rk = rowKey(tab);
        synchronized (rowLock) {
            loadShown();
            Map<String, Pick> byKey = new HashMap<>();
            for (Pick p : pool) byKey.put(key(p), p);
            List<Pick> row = new ArrayList<>(), had = rows.get(rk);
            if (had != null) {
                for (Pick p : had) if (byKey.containsKey(key(p))) row.add(byKey.get(key(p)));
            } else {   // the process started again: the row as it was saved
                for (String k : cache.getString("row:" + rk, "").split(",")) if (byKey.containsKey(k)) row.add(byKey.get(k));
            }
            if (row.isEmpty()) {
                row = first(tab, pool);
                saveRow(rk, row);
            }
            rows.put(rk, row);
            return new ArrayList<>(row);
        }
    }

    /** The tab's titles that fit its choices (window, language, kind, side), without the ones you rated or favorited. */
    private List<Pick> candidates(Tabs.Tab tab) {
        List<Pick> list = fitting(tab);
        if (Kids.on()) list.removeIf(p -> !Kids.may(p));
        return list;
    }

    private List<Pick> fitting(Tabs.Tab tab) {
        List<Pick> list = new ArrayList<>();
        List<Pick> source = lists.get(tab.id);
        if (favoritesOn(tab)) return favorites(tab);
        if (tab.watchlist) {   // the watchlist, then the library's others; its filters narrow it
            String side = listSide(), language = tabLanguages(tab), only = tabKind(tab);
            Set<String> have = new HashSet<>(), watchlist = Account.watchlist(context);
            if (!side.equals(LIBRARY) && source != null) for (Pick p : source) if (watchlist.contains(key(p)) && Rows.watchlistHasArt(p.backdrop) && have.add(key(p))) list.add(p);
            List<Pick> library = JellyfinUser.on() && !side.equals(WATCH) ? lists.get(LIBRARY) : null;
            if (library != null) for (Pick p : library) if (have.add(key(p))) list.add(p);
            if (!only.isEmpty()) list.removeIf(p -> !only.equals(p.kind));
            String genres = tabGenres(tab);
            list.removeIf(p -> !Genres.fits(genres, p.kind, p.features));
            return Rows.filterListLanguage(list, language, p -> p.lang);
        }
        if (torrentsOn(tab)) {   // the feed whole, newest first: only the language filter narrows it (a dub counts)
            List<Pick> feed = lists.get(otherWhen());
            List<String> only = new ArrayList<>();
            for (String code : tabLanguages(tab).split(",")) if (!code.isEmpty()) only.add(code);
            List<String> copies = Arrays.asList(torrentCopies().split(","));
            long since = YTS.equals(otherWhen()) && YTS_LATEST.equals(ytsSort()) ? System.currentTimeMillis() - YTS_NEW_FOR : 0;
            if (feed != null) for (Pick p : feed) {
                if (p.releasedAt < since) continue;
                if (!p.hasCopy(copies)) continue;
                List<String> dubs = Arrays.asList(p.torrent.split("\\|")[0].split(", "));
                boolean speaks = only.isEmpty() || only.contains(p.lang);
                for (String code : only) speaks |= dubs.contains(Languages.name(code));
                if (speaks && list.size() < ROW_MAX) list.add(p);   // the list holds more: what other filters asked for
            }
            return list;
        }
        if (source == null) return list;
        if (tab.library || tab.torrents || tab.favorites) return new ArrayList<>(source);
        Set<String> rated = Account.seen(context), profileSeen = ProfileStore.get(context).seen;   // rated (👎 too) or favorited: gone
        String window = tab.trending ? trendingWindow() : null, languages = tabLanguages(tab), kind = tabKind(tab), genres = tabGenres(tab);
        String when = tab.other ? otherWhen() : "";
        for (Pick p : source) {
            String k = key(p);
            if (rated.contains(k) || profileSeen.contains(k)) continue;
            if (window != null && !inWindow(p.window, window)) continue;
            if (tab.other && !Arrays.asList(tab.languages).contains(p.lang)) continue;   // a language no longer watched
            if (tab.other && !when.isEmpty() && !when.equals(p.window)) continue;
            if (!Rows.speaks(languages, p.lang)) continue;
            if (!kind.isEmpty() && !p.kind.equals(kind)) continue;
            if (!Genres.fits(genres, p.kind, p.features)) continue;
            // Whether its details are in doesn't matter here: the row must not change as they arrive (they fill the card in
            // place). Any service: Stremio finds a stream for what the TV's apps lack.
            list.add(p);
        }
        return list;
    }

    /** A row belongs to its tab and the choices made on it: another window, language, kind, genre or side is another row. */
    String rowKey(Tabs.Tab tab) {
        return tab.id + "|" + (tab.trending ? trendingWindow() : "") + "|" + tabLanguages(tab) + "|" + tabKind(tab)
                + "|" + (tab.other ? otherWhen() + (YTS.equals(otherWhen()) ? ytsSort() : "") : tab.watchlist ? listSide() + (favoritesOn(tab) ? favShow() + favSort() : "") : "") + "|" + tabGenres(tab);
    }

    private void saveRow(String rk, List<Pick> row) {
        StringBuilder keys = new StringBuilder();
        for (Pick p : row) keys.append(keys.length() == 0 ? "" : ",").append(key(p));
        cache.edit().putString("row:" + rk, keys.toString()).apply();
    }

    /** The profile's order where it has one (the titles with details), then the rest as TMDB listed them. */
    private List<Pick> ordered(Tabs.Tab tab, List<Pick> pool) {
        List<Pick> r = ranked.get(tab.id);
        if (r == null || r.isEmpty()) return pool;
        Set<Pick> in = new HashSet<>(pool);
        List<Pick> out = new ArrayList<>();
        for (Pick p : r) if (in.remove(p)) out.add(p);
        for (Pick p : pool) if (in.contains(p)) out.add(p);
        return out;
    }

    /** The titles a row may still take: not in `not`, not below the floor, not shown in the last two weeks. Under rowLock. */
    private List<Pick> unseen(Tabs.Tab tab, List<Pick> pool, Set<String> not) {
        long now = System.currentTimeMillis();
        List<Pick> out = new ArrayList<>();
        for (Pick p : ordered(tab, pool)) {
            String k = key(p);
            if (not.contains(k) || low.contains(k) || Rows.away(shownAt.get(k), now, comebacks.getOrDefault(k, 0))) continue;
            out.add(p);
        }
        return out;
    }

    /**
     * A new row's first CARDS: what is just out and was never shown leads, then the new and popular ones, in the
     * profile's order. Without a profile, never two of a franchise ("Law & Order" and "Law & Order: Special…") and on
     * Trending narrowed to some languages never more than CARDS - 2 of one when the list has others. Under rowLock.
     */
    private List<Pick> first(Tabs.Tab tab, List<Pick> pool) {
        long now = System.currentTimeMillis();
        boolean plain = ranked.get(tab.id) == null || ranked.get(tab.id).isEmpty();
        Set<String> langs = new HashSet<>();
        for (Pick p : pool) langs.add(p.lang);
        List<Pick> fresh = new ArrayList<>(), popular = new ArrayList<>(), others = new ArrayList<>();
        for (Pick p : unseen(tab, pool, new HashSet<String>())) {
            if (!Rows.POPULAR.equals(p.src)) others.add(p);
            else if (shownAt.get(key(p)) == null && p.releasedAt > now - NEW_FOR) fresh.add(p);
            else popular.add(p);
        }
        fresh.addAll(popular);
        fresh.addAll(others);   // only when the new and popular ones don't fill the set
        int perLanguage = plain && tab.trending && !tabLanguages(tab).isEmpty() && langs.size() > 1 ? CARDS - 2 : Integer.MAX_VALUE;
        List<Pick> out = new ArrayList<>();
        for (Pick p : fresh) {
            if (out.size() >= CARDS) break;
            boolean again = false;
            int n = 0;
            for (Pick q : out) {
                again |= plain && franchise(q.title).equals(franchise(p.title));
                if (q.lang.equals(p.lang)) n++;
            }
            if (!again && n < perLanguage) out.add(p);
        }
        return out;
    }

    private void loadShown() {
        if (shownLoaded) return;
        shownLoaded = true;
        try {
            File f = shownFile();   // a file of its own (not the cache's prefs), so Backup keeps it
            String saved;
            if (f.exists()) try (FileInputStream in = new FileInputStream(f)) { saved = read(in); }
            else saved = cache.getString("shown", "{}");
            JSONObject o = new JSONObject(saved), n = (JSONObject) o.remove("#");   // "#": the comebacks
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                shownAt.put(k, o.getLong(k));
                if (n != null && n.has(k)) comebacks.put(k, n.getInt(k));
            }
        } catch (Exception ignored) {
        }
    }

    private File shownFile() {
        return new File(ProfileStore.dir(context), "shown.json");
    }

    /** The cards in the row's slots right now: they count as shown (HomeView says, as the row moves). */
    void shown(List<Pick> visible) {
        final String json;
        synchronized (rowLock) {
            loadShown();
            long now = System.currentTimeMillis();
            boolean added = false;
            for (Pick p : visible) {
                if (p.id < 0) continue;
                Long was = shownAt.put(key(p), now);
                boolean cameBack = was != null && now - was >= Rows.AWAY;
                if (cameBack) comebacks.merge(key(p), 1, Integer::sum);
                added |= was == null || cameBack;
            }
            if (!added) return;   // the same cards again: their time is written with the next new one
            JSONObject o = new JSONObject(), n = new JSONObject();
            try {
                for (java.util.Iterator<Map.Entry<String, Long>> it = shownAt.entrySet().iterator(); it.hasNext(); ) {
                    Map.Entry<String, Long> e = it.next();
                    if (now - e.getValue() > 90 * 86_400_000L) {   // past the longest rest (8 weeks)
                        it.remove();
                        comebacks.remove(e.getKey());
                    } else {
                        o.put(e.getKey(), e.getValue());
                        if (comebacks.containsKey(e.getKey())) n.put(e.getKey(), comebacks.get(e.getKey()));
                    }
                }
                o.put("#", n);
            } catch (org.json.JSONException ignored) {
            }
            json = o.toString();
        }
        rowIo.execute(() -> {
            File f = shownFile(), part = new File(f.getPath() + ".part");
            //noinspection ResultOfMethodCallIgnored
            f.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                return;
            }
            //noinspection ResultOfMethodCallIgnored
            part.renameTo(f);
            Backup.changed(context);
        });
    }

    /** The home screen goes behind an app or the screensaver... */
    void left() {
        cache.edit().putLong("leftAt", System.currentTimeMillis()).apply();
    }

    /** ...and comes back: after more than an hour away, every tab starts a new row. */
    void back() {
        long at = cache.getLong("leftAt", 0), now = System.currentTimeMillis();
        if (at == 0 || (now - at < HOUR && now >= at)) return;
        SharedPreferences.Editor e = cache.edit().remove("leftAt");
        for (String k : cache.getAll().keySet()) if (k.startsWith("row:")) e.remove(k);
        e.apply();
        synchronized (rowLock) { rows.clear(); }
        dry.clear();
    }

    /**
     * "Other picks" (OK on the open tab): a new row, of titles the TV hasn't shown you lately. Your watchlist and
     * library are fetched again instead.
     */
    void fresh(Tabs.Tab tab) {
        if (tab == null) return;
        if (tab.own() || side(tab) != null) {
            if (side(tab) != null) myListFailedAt.remove(side(tab));
            if (tab.watchlist) myListFailedAt.remove(LIBRARY);   // OK on the tab: you may have just turned the computer on
            reload(tab, 0);
            return;
        }
        String rk = rowKey(tab);
        synchronized (rowLock) { rows.remove(rk); }
        cache.edit().remove("row:" + rk).apply();
        dry.remove(rk);
        refreshIfStale();
    }

    /** The row's next cards are on their way. */
    boolean loadingMore(Tabs.Tab tab) {
        return tab != null && extending.contains(rowKey(tab));
    }

    /**
     * The row's next CARDS, in the background (the home screen asks when the focus nears the row's end): the listeners
     * hear when they are in. Nothing when the row is full, is being extended, or found nothing more lately.
     */
    void more(Tabs.Tab tab) {
        if (!hasKey(context) || tab == null || tab.own()) return;
        final String rk = rowKey(tab);
        if (favoritesOn(tab)) return;   // the whole list is in the row
        if (torrentsOn(tab)) {
            if (YTS.equals(otherWhen())) moreYts(tab, rk);
            else moreTorrents(tab, rk);
            return;
        }
        List<Pick> l = lists.get(tab.id);
        if (l == null || l.isEmpty()) return;   // no list yet: the refresh brings it
        Long at = dry.get(rk);
        long now = System.currentTimeMillis();
        if (at != null && now - at < DRY_WAIT && now >= at) return;
        synchronized (rowLock) {
            List<Pick> row = rows.get(rk);
            if (row != null && row.size() >= ROW_MAX) return;
        }
        if (!extending.add(rk)) return;
        rowIo.execute(() -> {
            try {
                extend(tab, rk);
            } catch (Exception e) {
                dry.put(rk, System.currentTimeMillis() - DRY_WAIT + 60_000L);   // TMDB didn't answer: a minute
                AppLog.w("more cards for " + tab.id + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            } finally {
                extending.remove(rk);
                notifyListeners();
            }
        });
    }

    /**
     * Adds a set to the row: on a language tab 3 new or popular titles, 2 of the best rated of all time and 1 that
     * TMDB recommends for a title you rated highly (Rows.mix); on the others, the next of their list. When the tab's
     * list runs short of a source, more is read from TMDB (deeper). Each title gets its details first: the floor
     * (Rows.good) and the profile's order need them.
     */
    private void extend(Tabs.Tab tab, String rk) throws Exception {
        boolean mixed = !tab.trending && !tab.other;
        Profile profile = ProfileStore.get(context);
        List<Pick> add = new ArrayList<>();
        Set<String> not = new HashSet<>();
        int place;
        synchronized (rowLock) {
            List<Pick> row = rows.get(rk);
            if (row != null) for (Pick p : row) not.add(key(p));
            place = not.size();
        }
        for (int round = 0; round < 5 && add.size() < CARDS; round++) {
            int n = CARDS - add.size();
            int[] want = mixed ? Rows.quota(n) : new int[] {n, 0, 0};
            List<Pick> batch = null;
            for (int pass = 0; pass < 4 && batch == null; pass++) {   // deeper up to three times: a page can hold only titles the list has
                List<Pick> c;
                synchronized (rowLock) { c = unseen(tab, candidates(tab), not); }
                List<String> srcs = new ArrayList<>();
                for (Pick p : c) srcs.add(mixed ? p.src : Rows.POPULAR);
                int[] have = Rows.count(srcs);
                boolean[] need = {have[0] < want[0], have[1] < want[1], have[2] < want[2]};
                if (pass < 3 && (need[0] || need[1] || need[2])) {
                    boolean grew = deeper(tab, need);
                    if (grew || pass < 2) continue;   // the list grew (or the next page may): look again
                }
                batch = new ArrayList<>();
                for (int i : Rows.mix(srcs, n)) batch.add(c.get(i));
            }
            if (batch.isEmpty()) break;
            detailAll(batch, WANTED_WAIT);
            long now = System.currentTimeMillis();
            for (Pick p : batch) {
                not.add(key(p));
                if (!p.detailed) continue;   // TMDB didn't give its details: another takes its place
                boolean liked = false;
                for (String f : p.features) liked |= (f.startsWith("c:") || f.startsWith("dir:")) && profile.weight(f) > 0;
                if (Rows.good(place + add.size(), p.imdb > 0 ? p.imdb : p.score, p.releasedAt, now, liked)) add.add(p);
                else low.add(key(p));
            }
        }
        if (add.size() < CARDS) {
            // TMDB has nothing more that you weren't shown lately (a short list: the best rated of the month has a
            // handful): rather than an empty or a short row, the ones shown longest ago come back.
            List<Pick> again = new ArrayList<>();
            final Map<String, Long> at = new HashMap<>();
            synchronized (rowLock) {
                for (Pick p : candidates(tab)) {
                    String k = key(p);
                    if (not.contains(k) || low.contains(k)) continue;
                    again.add(p);
                    at.put(k, shownAt.containsKey(k) ? shownAt.get(k) : 0L);
                }
            }
            java.util.Collections.sort(again, (x, y) -> Long.compare(at.get(key(x)), at.get(key(y))));
            again = again.subList(0, Math.min(again.size(), CARDS - add.size()));
            detailAll(again, WANTED_WAIT);
            for (Pick p : again) if (p.detailed) add.add(p);
        }
        if (add.isEmpty()) {
            dry.put(rk, System.currentTimeMillis());
            AppLog.w("more cards for " + tab.id + ": none left");
            return;
        }
        if (!profile.isEmpty()) {   // the set in the profile's order: the best fit is the one you land on first
            rankAll();
            final List<Pick> r = ranked.get(tab.id);
            if (r != null) java.util.Collections.sort(add, (x, y) -> Integer.compare(r.indexOf(x) < 0 ? r.size() : r.indexOf(x), r.indexOf(y) < 0 ? r.size() : r.indexOf(y)));
        }
        synchronized (rowLock) {
            List<Pick> row = rows.get(rk);
            if (row == null) return;   // a new row was asked for meanwhile
            for (Pick p : add) if (row.size() < ROW_MAX && !row.contains(p)) row.add(p);
            saveRow(rk, row);
            AppLog.w("more cards for " + tab.id + ": " + add.size() + ", the row has " + row.size());
        }
        save();
        notifyListeners();
        for (Pick p : add) findLink(p);   // needed only when OK is pressed: after the cards are up
        save();
    }

    /** One page of a query whose depth is kept in the cache under `depthKey` (first use: the page after `from`). */
    private List<Pick> page(String query, String depthKey, int from, String kind, String language, boolean strict, Set<String> skip, String src) throws Exception {
        int page = cache.getInt(depthKey, from) + 1;
        List<Pick> out = new ArrayList<>();
        JSONObject r = get(query + "&page=" + page);
        JSONArray a = r.getJSONArray("results");
        for (int i = 0; i < a.length(); i++) add(out, a.getJSONObject(i), kind, language, strict, skip);
        for (Pick p : out) p.src = src;
        // Past the last page: from the start again (what was shown two weeks ago may come back). TMDB serves 500 pages.
        cache.edit().putInt(depthKey, page >= Math.min(500, r.optInt("total_pages", 1)) ? 0 : page).apply();
        return out;
    }

    /**
     * Reads further into TMDB for the sources a tab's row lacks (`need`: popular, best rated, recommended) and adds
     * what it finds to the tab's list. False: nothing new came.
     */
    private boolean deeper(Tabs.Tab tab, boolean[] need) throws Exception {
        Set<String> skip = seenKeys();
        List<Pick> found = new ArrayList<>();
        String common = "&language=" + lang() + "&include_adult=false" + (Config.HIDE_ANIMATION ? "&without_genres=" + ANIMATION : "");
        String kindOnly = tabKind(tab), genres = tabGenres(tab);
        if (tab.trending) {   // the next page of the window on screen
            String window = trendingWindow(), dk = "trending:" + window + ":" + genres, only = tabLanguages(tab);
            // Today and this week take no language on TMDB: its lists are read on, and the chosen languages' titles kept
            // (measured 2027-01-02: 25 pages of the day's films hold 10 Tamil, 9 Telugu, 11 Hindi; no Indian series at all).
            boolean read = (window.equals("day") || window.equals("week")) && !Languages.asked(only).isEmpty();
            if (read) {
                int from = depths.getOrDefault(dk + ":" + only, 0);
                if (from >= 500) return false;
                List<Future<JSONObject>> pages = new ArrayList<>();   // side by side: one after another they took 5 s a go
                List<String> kinds = new ArrayList<>();
                for (int page = from + 1; page <= from + TREND_PAGES; page++) {   // page by page, so the list's order is kept
                    for (String kind : new String[] {"movie", "tv"}) {
                        if (!kindOnly.isEmpty() && !kindOnly.equals(kind)) continue;
                        final String path = trendingPath(window, kind, null) + "&page=" + page;
                        pages.add(searchPages.submit(() -> get(path)));
                        kinds.add(kind);
                    }
                }
                for (int n = 0; n < pages.size(); n++) {
                    JSONArray a = pages.get(n).get().getJSONArray("results");
                    for (int i = 0; i < a.length(); i++) {
                        String language = a.getJSONObject(i).optString("original_language", "");
                        if (Rows.speaks(only, language)) add(found, a.getJSONObject(i), kinds.get(n), language, false, skip);
                    }
                }
                depths.put(dk + ":" + only, from + TREND_PAGES);
            }
            // International is TMDB's own lists, narrowed in the row: it can't be asked for "every language but India's".
            if (!read && (only.isEmpty() || Arrays.asList(only.split(",")).contains(Languages.INTL))) {
                int page = depths.getOrDefault(dk, genres.isEmpty() ? 1 : 0) + 1;   // the list itself was read without a genre
                if (page > 500) return false;
                for (String kind : new String[] {"movie", "tv"}) {
                    if (!kindOnly.isEmpty() && !kindOnly.equals(kind)) continue;
                    String path = trendingPath(window, kind, null), with = withGenres(genres, kind);
                    if (with == null) continue;
                    JSONArray a = get(path + (path.startsWith("/discover/") ? with : "") + "&page=" + page).getJSONArray("results");
                    for (int i = 0; i < a.length(); i++) add(found, a.getJSONObject(i), kind, a.getJSONObject(i).optString("original_language", ""), false, skip);
                }
                depths.put(dk, page);
            }
            // The languages chosen: a page of each, taken in turn (one list of them all would be Hindi's).
            List<List<Pick>> each = new ArrayList<>();
            for (String language : read ? new ArrayList<String>() : Languages.asked(only)) {
                int page = depths.getOrDefault(dk + ":" + language, 0) + 1;
                for (String kind : new String[] {"movie", "tv"}) {
                    String with = withGenres(genres, kind);
                    if (with == null || page > 500 || (!kindOnly.isEmpty() && !kindOnly.equals(kind))) continue;
                    boolean strict = strict(language, kind) && !rated(window);
                    List<Pick> l = new ArrayList<>();
                    JSONArray a = get(trendingPath(window, kind, language) + with + "&page=" + page).getJSONArray("results");
                    for (int i = 0; i < a.length(); i++) add(l, a.getJSONObject(i), kind, language, strict, skip);
                    each.add(l);
                }
                depths.put(dk + ":" + language, page);
            }
            roundRobin(found, new HashSet<String>(), each, Integer.MAX_VALUE);
            int n = addToPool(tab, found, window);
            if (!only.isEmpty()) AppLog.w("trending: " + window + " in " + only + " brought " + n + " more titles");
            return n > 0;
        }
        if (tab.other) {   // the next stretch of days, further back or further ahead, up to a year
            String when = otherWhen(), only = tabLanguages(tab);
            for (String side : new String[] {OUT, SOON}) {
                if (!when.isEmpty() && !when.equals(side)) continue;
                int span = side.equals(OUT) ? OTHER_OUT_DAYS : OTHER_SOON_DAYS, step = depths.getOrDefault("other:" + side + ":" + genres, genres.isEmpty() ? 0 : -1) + 1;
                if (span * step >= 365) continue;
                int from = span * step + 1, to = Math.min(365, span * (step + 1));
                for (String language : tab.languages) {
                    if (!Rows.speaks(only, language)) continue;
                    for (String kind : tab.kinds()) {
                        String with = withGenres(genres, kind);
                        if (with == null || (!kindOnly.isEmpty() && !kindOnly.equals(kind))) continue;
                        List<Pick> l = new ArrayList<>();
                        String dates = side.equals(OUT) ? premiered(kind, -to, -from) : premiered(kind, from, to);
                        JSONArray a = get("/discover/" + kind + "?with_original_language=" + language + "&sort_by=popularity.desc" + common + dates + with).getJSONArray("results");
                        for (int i = 0; i < a.length(); i++) add(l, a.getJSONObject(i), kind, language, false, skip);
                        for (Pick x : l) {
                            x.window = side;
                            x.other = side.equals(SOON);
                        }
                        found.addAll(l);
                    }
                }
                depths.put("other:" + side + ":" + genres, step);
            }
            return addToPool(tab, found, null) > 0;
        }
        String only = tabLanguages(tab);
        List<String> languages = new ArrayList<>(), kinds = new ArrayList<>();
        for (String language : tab.languages) if (Rows.speaks(only, language)) languages.add(language);
        for (String kind : tab.kinds()) if ((kindOnly.isEmpty() || kindOnly.equals(kind)) && withGenres(genres, kind) != null) kinds.add(kind);
        for (String language : languages) {
            boolean english = language.equals("en");
            for (String kind : kinds) {
                boolean movie = kind.equals("movie");
                String base = "/discover/" + kind + "?with_original_language=" + language + common + withGenres(genres, kind),
                        dk = "deep:" + tab.id + ":" + language + ":" + kind + (genres.isEmpty() ? "" : ":" + genres);
                int minVotes = movie ? 10 : SERIES_MIN_VOTES;
                if (need[0]) found.addAll(page(base + "&sort_by=popularity.desc&vote_count.gte=" + minVotes, dk + ":p", genres.isEmpty() ? 1 : 0, kind, language, false, skip, Rows.POPULAR));   // from page 2: the list itself stops at the first page that fills it
                // The best rated of all time: with enough votes for the average to mean something in that language
                int topVotes = english ? (movie ? 1000 : 300) : (movie ? 50 : 10);
                if (need[1]) found.addAll(page(base + "&sort_by=vote_average.desc&vote_count.gte=" + topVotes, dk + ":t", 0, kind, language, false, skip, Rows.TOP));
            }
        }
        Long recDry = dry.get("rec:" + tab.id);
        if (need[2] && (recDry == null || System.currentTimeMillis() - recDry > LIST_EVERY)) {
            // TMDB's recommendations for what you rated 8 or more, two titles at a time, the best rated first
            List<Map.Entry<String, Double>> seeds = new ArrayList<>();
            for (Map.Entry<String, Double> e : Account.rated(context).entrySet()) if (e.getValue() >= 8) seeds.add(e);
            java.util.Collections.sort(seeds, (x, y) -> x.getValue().equals(y.getValue()) ? x.getKey().compareTo(y.getKey()) : Double.compare(y.getValue(), x.getValue()));
            String dk = "deep:" + tab.id + ":r";
            int at = cache.getInt(dk, 0);
            for (int i = 0; i < 2 && at < seeds.size(); i++, at++) {
                String k = seeds.get(at).getKey();
                int colon = k.indexOf(':');
                String kind = colon <= 0 ? "" : k.substring(0, colon);
                if (!kinds.contains(kind)) continue;
                try {
                    JSONObject o = get("/" + kind + "/" + k.substring(colon + 1) + "?language=" + lang() + "&append_to_response=recommendations");
                    JSONObject recs = o.optJSONObject("recommendations");
                    JSONArray a = recs == null ? null : recs.optJSONArray("results");
                    List<Pick> l = new ArrayList<>();
                    for (int j = 0; a != null && j < a.length(); j++) {
                        String language = a.getJSONObject(j).optString("original_language", "");
                        if (languages.contains(language)) add(l, a.getJSONObject(j), kind, language, false, skip);
                    }
                    String why = Ui.trf("Because you rated {title} {n}/10", "title", o.optString(kind.equals("movie") ? "title" : "name"), "n", (int) Math.round(seeds.get(at).getValue()));
                    for (Pick p : l) {
                        p.src = Rows.REC;
                        p.why = p.reason = why;
                    }
                    found.addAll(l);
                } catch (Exception e) {
                    AppLog.w("recommendations for " + k + ": " + e.getMessage());
                }
            }
            if (at >= seeds.size()) dry.put("rec:" + tab.id, System.currentTimeMillis());   // through them all: again after the next refresh
            cache.edit().putInt(dk, at >= seeds.size() ? 0 : at).apply();
        }
        return addToPool(tab, found, null) > 0;
    }

    /** Adds titles to a tab's list (a new list: the old one may be read on another thread); on Trending, one already there joins `window`. Returns how many it took. */
    private int addToPool(Tabs.Tab tab, List<Pick> found, String window) {
        synchronized (listLock) {
            List<Pick> old = lists.get(tab.id), list = old == null ? new ArrayList<Pick>() : new ArrayList<>(old);
            Map<String, Pick> have = new HashMap<>();
            for (Pick p : list) have.put(key(p), p);
            int n = 0;
            for (Pick p : found) {
                Pick h = have.get(key(p));
                if (h == null) {
                    if (window != null) p.window = window;
                    list.add(p);
                    have.put(key(p), p);
                    n++;
                } else if (h.features.isEmpty() && !p.features.isEmpty()) {   // saved before titles came with their genres
                    h.features = p.features;
                    n++;
                } else if (window != null && !inWindow(h.window, window)) {
                    h.window += "," + window;
                    n++;
                }
            }
            if (n > 0) lists.put(tab.id, list);
            return n;
        }
    }

    /**
     * A tab's list fetched again: the titles in its rows stay (a row must not lose cards under you), and on a language
     * tab so do the ones never shown yet (what deeper() found, what fell off TMDB's first pages).
     */
    private void put(Tabs.Tab tab, List<Pick> list) {
        Set<String> inRow = new HashSet<>(), shown;
        synchronized (rowLock) {
            loadShown();
            for (Map.Entry<String, List<Pick>> e : rows.entrySet()) if (e.getKey().startsWith(tab.id + "|")) for (Pick p : e.getValue()) inRow.add(key(p));
            shown = new HashSet<>(shownAt.keySet());
        }
        boolean backlog = !tab.trending && !tab.other;
        synchronized (listLock) {
            List<Pick> old = lists.get(tab.id);
            Set<String> have = new HashSet<>();
            for (Pick p : list) have.add(key(p));
            if (old != null) for (Pick p : old) {
                String k = key(p);
                if (have.contains(k)) continue;
                if (inRow.contains(k) || (backlog && !shown.contains(k) && list.size() < POOL_MAX)) {
                    list.add(p);
                    have.add(k);
                }
            }
            lists.put(tab.id, list);
        }
    }

    /**
     * The tab's list fetched again now (OK on the open tab; My list when its tab opens), unless it was fetched
     * less than `olderThan` ago. False: nothing asked.
     */
    boolean reload(Tabs.Tab tab, long olderThan) {
        if (tab == null) return false;
        if (side(tab) != null) {   // the feed, or your favorites, alone: New & upcoming's own list keeps its age
            if (favoritesOn(tab) && !myListInBackoff(FAV)) Account.pullSoon();
            boolean asked = expire(side(tab), olderThan < 30_000 ? olderThan : 10 * 60_000);
            if (asked) refreshIfStale();
            return asked;
        }
        if (tab.watchlist && !myListInBackoff(tab.id)) Account.pullSoon();
        boolean asked = expire(tab.id, olderThan);
        // The library: opening the tab asks again after ten minutes; OK, or a download that just came in, at once.
        if (tab.watchlist && JellyfinUser.on()) asked |= expire(LIBRARY, olderThan < 30_000 ? olderThan : 10 * 60_000);
        if (asked || tab.watchlist) refreshIfStale();
        return asked;
    }

    private boolean expire(String id, long olderThan) {
        if (myListInBackoff(id)) return false;
        Long at = fetchedAt.get(id);
        long now = System.currentTimeMillis();
        if (at != null && now - at < olderThan && now >= at) return false;
        listAts.remove(id);
        return true;
    }

    /** reload()'s list hasn't come yet. */
    boolean reloading(Tabs.Tab tab) {
        if (tab == null) return false;
        return side(tab) != null ? waiting(side(tab)) : waiting(tab.id) || (tab.watchlist && JellyfinUser.on() && waiting(LIBRARY));
    }

    private boolean waiting(String id) {
        return !myListInBackoff(id) && !listAts.containsKey(id);
    }

    private boolean myListInBackoff(String id) {
        Long at = myListFailedAt.get(id);
        long now = android.os.SystemClock.elapsedRealtime();
        return Rows.myListInBackoff(at, now) || (LIBRARY.equals(id) && at != null && now - at < LIBRARY_WAIT);
    }

    /** HomeView: the tab on screen, whose cards trim() keeps. */
    void setCurrent(Tabs.Tab tab) { current = tab; }

    /** "Law & Order: Special Victims Unit" → "law & order" (what comes before ":" or " - "). */
    private static String franchise(String title) {
        String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
        int cut = t.indexOf(':');
        if (cut < 0) cut = t.indexOf(" - ");
        return (cut > 0 ? t.substring(0, cut) : t).trim();
    }

    /** Name of the service the pick is on ("Netflix"), or empty. */
    static String serviceName(Pick p) {
        return p == null || p.app == null ? "" : SERVICE_NAME.get(p.app);
    }

    /** The pick's ready backdrop (or null: builds it in the background and notifies when it's ready). */
    Backdrop backdrop(Pick p) {
        if (p == null || p.backdrop == null) return null;
        final String key = p.backdrop;    // the details may swap the image midway
        synchronized (images) {
            Backdrop b = images.get(key);
            if (b != null) return b;
            if (failedLately("i:" + key, imageWait(key))) return Jellyfin.isImage(key) ? plain : null;   // asked every frame: a failure waits a minute
            if (!pending.add(key)) return null;
        }
        imageIo.execute(() -> {
            try {
                loadImage(p);
            } finally {
                synchronized (images) { pending.remove(key); }
            }
        });
        return null;
    }

    private boolean hasImage(Pick p) {
        return p.backdrop != null && imageFile(p).exists();
    }

    private File imageFile(Pick p) {
        return new File(new File(context.getCacheDir(), "recs"), p.backdrop.replace("/", ""));
    }

    /** With a key: fetches the list if stale or the time of day (morning/afternoon/night) changed; then the details. */
    void refreshIfStale() {
        if (!hasKey(context)) return;
        libraryChanged();
        profileJob.consider(context, this);
        if (fetching) return;
        checkRegion();
        checkLanguages();
        long now = System.currentTimeMillis();
        // Your TMDB account: what you did here that TMDB hasn't got (the outbox's own backoff says when), and the pull of
        // what you rated and want to watch, every 6 hours.
        if (!syncing && Account.due(context, now)) syncSoon();
        long stamp = sourceStamp();   // a new key, country, animation choice or installed streaming-app set refetches
        boolean newKey = stamp != keyStamp;
        long sinceFail = now - failedAt;    // negative = the clock went back: don't wait
        if (!newKey && failedAt != 0 && sinceFail >= 0 && sinceFail < 10 * 60_000L) return;
        int p = period(now);
        boolean all = newKey || p != period || !fetchedLanguage.equals(Ui.language);
        List<Tabs.Tab> stale = new ArrayList<>();
        for (Tabs.Tab t : Tabs.sources()) {
            String id = t.id;
            if (t.own() && myListInBackoff(id)) continue;
            boolean feedAway = (t.torrents && !t.id.equals(otherWhen())) || (t.favorites && !FAV.equals(listSide()));
            if (feedAway && !lists.containsKey(id)) continue;   // Radarr asks every indexer for it, TMDB is asked a title at a time: not before it was ever chosen
            long at = listAts.getOrDefault(id, 0L);
            List<Pick> l = lists.get(id);
            boolean expired = l == null || at == 0 || now - at > (t.library || ((t.torrents || t.favorites) && !feedAway) ? LIBRARY_EVERY : LIST_EVERY) || now < at;
            if (expired || (!t.own() && (all || l.isEmpty()))) stale.add(t);
        }
        boolean missing = false;
        for (Pick pick : wanted()) {
            if (!pick.detailed) missing |= !failedLately("d:" + key(pick), WANTED_WAIT);
            else if (pick.backdrop != null && !hasImage(pick)) missing |= !failedLately("i:" + pick.backdrop, imageWait(pick.backdrop));
            missing |= needsLink(pick);
        }
        Profile profile = ProfileStore.get(context);
        List<Pick> toDetail = new ArrayList<>();
        if (!profile.isEmpty()) {   // the scorer needs every candidate's details, not just this hour's
            for (Tabs.Tab t : Tabs.sources()) {
                List<Pick> l = lists.get(t.id);
                if (l != null) for (Pick pick : l) if (!pick.detailed && !failedLately("d:" + key(pick), DETAILS_WAIT)) toDetail.add(pick);
            }
        }
        boolean rerank = rankedStamp != profile.builtAt;
        if (stale.isEmpty() && !missing && toDetail.isEmpty() && !rerank) return;
        keyStamp = stamp;
        fetching = true;
        io.execute(() -> {
            try {
                // Each tab's list is its own fetch, 10 minutes apart in age, so later refreshes don't all come due at once.
                // The tab on screen comes first, and each tab is shown as soon as its list and its cards' details are in
                // (one after another, with the Trending tab last, the screen stayed empty for a minute after a cold start).
                // One tab's failure (TMDB returned nothing for it, a reset mid-way) doesn't stop the other tabs' lists; only
                // when every stale tab failed does the whole refresh count as failed (10 min before the next try).
                List<Tabs.Tab> order = new ArrayList<>(stale);
                Tabs.Tab shown = current != null ? current : Tabs.enabled().get(0);
                if (order.remove(shown)) order.add(0, shown);
                if (shown.watchlist && order.remove(Tabs.MY_LIBRARY)) order.add(order.contains(shown) ? 1 : 0, Tabs.MY_LIBRARY);
                if (torrentsOn(shown) && order.remove(Tabs.byId(otherWhen()))) order.add(0, Tabs.byId(otherWhen()));
                if (favoritesOn(shown) && order.remove(Tabs.FAVORITES)) order.add(0, Tabs.FAVORITES);
                int listFailures = 0;
                String listError = "";
                for (int i = 0; i < order.size(); i++) {
                    Tabs.Tab t = order.get(i);
                    long started = System.currentTimeMillis();
                    try {
                        if (t.own()) {
                            if (!fetchMyList(t)) continue;
                        } else {
                            fetchList(t, p, stale.indexOf(t) * 10 * 60_000L);
                        }
                    } catch (Exception e) {
                        listFailures++;
                        listError = e.getMessage() == null ? e.toString() : e.getMessage();
                        AppLog.w("recommendations: " + t.id + ": " + listError);
                        continue;
                    }
                    detailTab(t);
                    AppLog.w("recommendations: " + t.id + " ready in " + (System.currentTimeMillis() - started) / 1000 + " s");
                    save();
                    notifyListeners();
                }
                if (!stale.isEmpty() && listFailures == stale.size()) throw new IOException(listError);
                if (!stale.contains(shown)) detailTab(shown);   // its list was here already: its row's details, if any are missing, first
                if (!stale.isEmpty()) {
                    StringBuilder sizes = new StringBuilder("lists:");
                    for (Tabs.Tab t : Tabs.sources()) {
                        List<Pick> list = lists.get(t.id);
                        sizes.append(' ').append(t.id).append(' ').append(list == null ? 0 : list.size());
                    }
                    AppLog.w(sizes.toString());
                }
                // One failing title doesn't stop the others; whatever has no app on the TV is not downloaded.
                int failures = 0, tried = 0;
                String last = "";
                // The cards' links (JustWatch, about 0.8 s each) are needed only when OK is pressed: after the cards are up.
                for (Pick pick : wanted()) if (pick.detailed) findLink(pick);
                if (!profile.isEmpty()) {   // the scorer needs every candidate's details, not just this hour's
                    List<Pick> candidates = new ArrayList<>();
                    for (Tabs.Tab t : Tabs.sources()) {
                        List<Pick> l = lists.get(t.id);
                        if (l == null) continue;
                        for (Pick pick : l) {
                            if (pick.detailed || failedLately("d:" + key(pick), DETAILS_WAIT)) continue;
                            if (t.trending && !inWindow(pick.window, trendingWindow())) continue;   // the other lists' titles: when they are on screen
                            candidates.add(pick);
                        }
                    }
                    detailAll(candidates, DETAILS_WAIT);
                    rankAll();
                }
                for (Pick pick : wanted()) {
                    if (!pick.detailed && failedLately("d:" + key(pick), WANTED_WAIT)) continue;
                    if (pick.detailed && pick.backdrop == null) continue;
                    if (pick.detailed && !hasImage(pick) && failedLately("i:" + pick.backdrop, imageWait(pick.backdrop)) && !needsLink(pick)) continue;
                    tried++;
                    try {
                        if (!pick.detailed) fetchDetails(pick);
                        if (pick.backdrop != null) download(pick);
                    } catch (Exception e) {
                        if (pick.detailed) imageFailed(pick.backdrop);
                        else failed.put("d:" + key(pick), System.currentTimeMillis());
                        if (pick.detailed && Jellyfin.isImage(pick.backdrop)) continue;   // its computer is off, or the item has no picture: not an error
                        failures++;
                        last = e.getMessage() == null ? e.toString() : e.getMessage();
                        AppLog.w((pick.detailed ? "image “" : "details “") + pick.title + "”: " + last);
                    }
                    findLink(pick);
                }
                save();
                // Titles failing is said (Settings) but doesn't pause the refresh: each waits its own minute(s); a list
                // failing (fetchList threw above) does pause it, 10 minutes.
                error = tried > 0 && failures == tried ? last : "";
                failedAt = 0;
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                failedAt = System.currentTimeMillis();
                AppLog.w("recommendations: " + error);
            } finally {
                fetching = false;
                writeStatus();
                notifyListeners();
            }
        });
    }

    /**
     * Details for this hour's cards of a tab, several at once, so the tab can be shown (the home screen fetches their
     * images itself). A title that turns out not to play here leaves the row and another takes its place: a few rounds.
     */
    private void detailTab(Tabs.Tab t) {
        List<Pick> todo = new ArrayList<>();
        for (Pick pick : now(t)) if (!pick.detailed && !failedLately("d:" + key(pick), WANTED_WAIT)) todo.add(pick);
        if (!todo.isEmpty()) detailAll(todo, WANTED_WAIT);
    }

    /**
     * Details for these titles, in batches of 8 on four threads. Before each batch, whatever the row on screen still lacks
     * goes first (the tab or the Trending list may have changed meanwhile), and the screen is told as soon as it's in.
     * Errors are logged and remembered for `wait`, not thrown: the rest goes on.
     */
    private void detailAll(List<Pick> picks, long wait) {
        java.util.ArrayDeque<Pick> queue = new java.util.ArrayDeque<>(picks);
        while (true) {
            List<Pick> batch = new ArrayList<>();
            Tabs.Tab t = current;
            if (t != null) for (Pick pick : now(t)) if (!pick.detailed && !failedLately("d:" + key(pick), WANTED_WAIT) && !batch.contains(pick)) batch.add(pick);
            boolean onScreen = !batch.isEmpty();
            while (batch.size() < 8 && !queue.isEmpty()) {
                Pick pick = queue.poll();
                if (!pick.detailed && !batch.contains(pick)) batch.add(pick);
            }
            if (batch.isEmpty()) return;
            List<Future<?>> jobs = new ArrayList<>();
            for (Pick pick : batch) {
                jobs.add(detailIo.submit(() -> {
                    try {
                        fetchDetails(pick);
                    } catch (Exception e) {
                        failed.put("d:" + key(pick), System.currentTimeMillis());
                        AppLog.w("details “" + pick.title + "”: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                    }
                }));
            }
            for (Future<?> job : jobs) {
                try {
                    job.get();
                } catch (Exception ignored) {   // its own failure is logged above
                }
            }
            if (onScreen) notifyListeners();
        }
    }

    /** True when what you do here reaches your TMDB account (its token is on the TV). */
    boolean hasAccount() {
        return Account.token(context) != null;
    }

    /** TMDB refused the token on the TV: nothing goes out until recs.py token puts a new one. */
    boolean tokenRefused() {
        return Account.tokenRefused(context);
    }

    private volatile boolean syncing;

    /** After a verdict on the TV, and on the tick when Account.due: the outbox out, the account in (in the background). */
    void syncSoon() {
        if (syncing) return;
        syncing = true;
        io.execute(() -> {
            try {
                List<String> watchlist = new ArrayList<>(Account.watchlist(context));
                boolean changed = Account.sync(context);
                if (!watchlist.equals(new ArrayList<>(Account.watchlist(context)))) listAts.remove("mylist");
                if (changed) rankAll();
            } catch (Exception e) {
                AppLog.w("tmdb sync: " + e);
            } finally {
                syncing = false;
                writeStatus();
                notifyListeners();
            }
        });
    }

    /** Home screen design: the ready images are rebuilt for it (the light design uses cards, not the whole photo). */
    void setLight(boolean value) {
        if (value == light) return;
        light = value;
        synchronized (images) {
            for (Backdrop b : images.values()) retire(b);
            images.clear();
        }
    }

    /**
     * Frees a backdrop's GPU copies on the main thread: the screen takes a backdrop from `images` on every frame and
     * draws it in that same frame, so what is gone from the map by the next frame is drawn no more.
     */
    private void retire(final Backdrop b) {
        main.post(b::release);
    }

    /**
     * Screensaver: the picks with an app on the TV and an image already on disk, starting with this hour's (the
     * featured one first), never two from the same franchise.
     */
    List<Pick> showcase() {
        List<Pick> out = new ArrayList<>();
        if (!hasKey(context) || People.stale(context)) return out;   // stale: somebody else's by now (Android 11's screensaver, in the main process)
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Pick p : wanted()) if (hasImage(p) && seen.add(franchise(p.title))) out.add(p);
        for (Pick p : all()) if (p.detailed && hasImage(p) && seen.add(franchise(p.title))) out.add(p);
        return out;
    }

    /** The pick's original image if it's already on disk (the screensaver loads it in its own way), or null. */
    File readyImage(Pick p) {
        return hasImage(p) ? imageFile(p) : null;
    }

    /**
     * While the screensaver is showing: details and image for every pick in the list (not just this hour's), one at a
     * time in the background, so it has more photos. Not used otherwise.
     */
    void prefetchAll() {
        if (!hasKey(context) || fetching) return;
        long sinceFail = System.currentTimeMillis() - failedAt;
        if (failedAt != 0 && sinceFail >= 0 && sinceFail < 10 * 60_000L) return;
        List<Pick> todo = new ArrayList<>();
        for (Pick p : all()) if (!p.detailed || !hasImage(p)) todo.add(p);
        if (todo.isEmpty()) return;
        fetching = true;
        io.execute(() -> {
            int failures = 0;
            String last = "";
            try {
                // One failing title (gone from TMDB, an image that won't download) doesn't stop the others.
                for (Pick p : todo) {
                    try {
                        if (!p.detailed) fetchDetails(p);
                        download(p);
                    } catch (Exception e) {
                        failures++;
                        last = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                save();
                if (failures == todo.size()) {
                    error = last;
                    failedAt = System.currentTimeMillis();
                    AppLog.w("recommendations (screensaver): " + last);
                }
            } finally {
                fetching = false;
                notifyListeners();
            }
        });
    }

    /** The first cards of every tab's row, without repeats: kept ready (details, picture, link). The rest of a row gets its own as it grows. */
    List<Pick> wanted() {
        List<Pick> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Tabs.Tab t : Tabs.enabled()) {
            List<Pick> row = now(t);
            for (Pick p : row.subList(0, Math.min(CARDS, row.size()))) if (seen.add(key(p))) out.add(p);
        }
        return out;
    }

    /** Movies and shows are numbered separately on TMDB: a pick is identified by type + number. */
    static String key(Pick p) {
        return p.kind + ":" + p.id;
    }

    private void notifyListeners() {
        main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onRecs(); });
    }

    // MARK: - TMDB

    /**
     * One tab's list: for each of its languages and kinds, what is popular now and what is new (movies from the past
     * year, series with an episode in the past 3 months), on any service (the card says where it streams; Stremio finds
     * a stream for what the TV's apps lack), merged round-robin over the languages and kinds so each gets its share, up to 24. /trending can't filter by language, so popularity on /discover stands
     * in for "trending"; the details (and the app each title is on) come later, as for upstream's new releases.
     */
    private void fetchList(Tabs.Tab tab, int p, long ageOffset) throws Exception {
        if (tab.trending) {
            fetchTrending(tab, p, ageOffset);
            return;
        }
        if (tab.other) {
            fetchOther(tab, p, ageOffset);
            return;
        }
        String common = "&language=" + lang() + "&include_adult=false&sort_by=popularity.desc" + (Config.HIDE_ANIMATION ? "&without_genres=" + ANIMATION : "");
        List<List<Pick>> popular = new ArrayList<>(), fresh = new ArrayList<>();
        Set<String> skip = seenKeys();
        for (String language : tab.languages) {
            for (String kind : tab.kinds()) {
                // Series get far fewer TMDB votes than movies (JioHotstar's Tamil shows sit at 2 to 7): a lower bar for them.
                int minVotes = kind.equals("tv") ? SERIES_MIN_VOTES : 10;
                String base = "/discover/" + kind + "?with_original_language=" + language + "&vote_count.gte=" + minVotes + common;
                String window = kind.equals("movie")
                        ? "&primary_release_date.gte=" + day(-365) + "&primary_release_date.lte=" + day(0)
                        : "&air_date.gte=" + day(-90) + "&air_date.lte=" + day(0);
                List<Pick> hot = new ArrayList<>(), recent = new ArrayList<>();
                pages(hot, base, kind, language, false, skip);
                pages(recent, base + window, kind, language, false, skip);
                popular.add(hot);
                fresh.add(recent);
            }
        }
        // New first (what to see this month), then the popular ones, round-robin over languages and kinds, up to 24.
        List<Pick> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        roundRobin(list, seen, fresh, LIST_SIZE);
        roundRobin(list, seen, popular, LIST_SIZE);
        if (list.isEmpty()) throw new IOException("TMDB returned no recommendations for " + tab.label);
        // A title the old list had keeps its details (and its card can be opened at once; the 6-hour refresh fetched them all again).
        List<Pick> old = lists.get(tab.id);
        Map<String, Pick> known = new HashMap<>();
        if (old != null) for (Pick x : old) if (x.detailed) known.put(key(x), x);
        for (int i = 0; i < list.size(); i++) {
            Pick k = known.get(key(list.get(i)));
            if (k == null) continue;
            k.popularity = list.get(i).popularity;
            list.set(i, k);
        }
        put(tab, list);
        listAts.put(tab.id, System.currentTimeMillis() - ageOffset);
        fetchedAt.put(tab.id, System.currentTimeMillis());
        period = p;
        fetchedLanguage = Ui.language;
    }

    /** Counts the choices made on the tabs (window, language, kind, side): HomeView names its tabs again when it moves. */
    volatile int choices;

    /** A movies-and-series tab's filter: "movie", "tv" or "" for both. Kept across restarts. */
    String tabKind(Tabs.Tab tab) {
        return tab.kind != null ? "" : cache.getString("kind:" + tab.id, "");
    }

    void setTabKind(Tabs.Tab tab, String kind) {
        cache.edit().putString("kind:" + tab.id, kind).apply();
        chosen();
    }

    /** After a choice on a tab (its list, window, language or kind): the row follows at once, and its details are fetched now. */
    private void chosen() {
        choices++;
        notifyListeners();
        main.post(() -> {
            try {
                refreshIfStale();
            } catch (Exception e) {
                AppLog.w("refresh after tab choice: " + e);
            }
        });
    }

    /**
     * A tab's language filter: TMDB codes, comma separated ("ta,te"), or "" for all of them. Kept across restarts.
     * Trending with a region and none of its languages chosen: the region (one of Languages' groups).
     */
    String tabLanguages(Tabs.Tab tab) {
        String on = chosenLanguages(tab);
        return on.isEmpty() && tab.trending ? trendingRegion() : on;
    }

    /** The languages checked in the tab's list, of the ones it offers now (one saved before the region or the home's languages changed is left out). */
    String chosenLanguages(Tabs.Tab tab) {
        List<String> out = new ArrayList<>(languageChoices(tab));
        out.retainAll(Arrays.asList(cache.getString(languagesKey(tab), "").split(",")));
        return String.join(",", out);
    }

    /** The languages the tab's list offers: on Trending with a region chosen, that region's. */
    List<String> languageChoices(Tabs.Tab tab) {
        List<String> region = tab.trending ? Languages.of(trendingRegion()) : new ArrayList<String>();
        return region.isEmpty() ? Tabs.choices(tab) : region;
    }

    /** Trending's region: Languages.INTL, INDIA, SOUTH, or "" for everywhere. The Languages list then narrows it. */
    String trendingRegion() {
        return cache.getString("trendingRegion", "");
    }

    void setTrendingRegion(String region) {
        cache.edit().putString("trendingRegion", region).apply();
        chosen();
    }

    void setTabLanguages(Tabs.Tab tab, String languages) {
        cache.edit().putString(languagesKey(tab), languages).apply();
        chosen();
    }

    /** A tab's genre filter: Genres.ALL's names, comma separated, or "" for any. Kept across restarts. */
    String tabGenres(Tabs.Tab tab) {
        List<String> out = new ArrayList<>(Genres.offered(tabKind(tab)));
        out.retainAll(Arrays.asList(cache.getString("genres:" + tab.id, "").split(",")));
        return String.join(",", out);
    }

    void setTabGenres(Tabs.Tab tab, String genres) {
        cache.edit().putString("genres:" + tab.id, genres).apply();
        chosen();
    }

    /** What the tab's genre filter offers: on My list only what is in it (and what is chosen), elsewhere TMDB has more of each. */
    List<String> genreChoices(Tabs.Tab tab) {
        List<String> out = Genres.offered(tabKind(tab));
        if (!tab.watchlist) return out;
        List<Pick> mine = new ArrayList<>();
        for (String id : new String[] {tab.id, LIBRARY, FAV}) if (lists.get(id) != null) mine.addAll(lists.get(id));
        List<String> on = Arrays.asList(tabGenres(tab).split(","));
        out.removeIf(g -> !on.contains(g) && mine.stream().noneMatch(p -> Genres.fits(g, p.kind, p.features)));
        return out;
    }

    /** The genre filter in a /discover query; null when TMDB has none of the chosen genres for this kind. */
    private static String withGenres(String genres, String kind) {
        if (genres.isEmpty()) return "";
        String ids = Genres.query(genres, kind);
        return ids.isEmpty() ? null : "&with_genres=" + ids.replace("|", "%7C");
    }

    private static String languagesKey(Tabs.Tab tab) {
        return tab.trending ? "trendingLanguage" : tab.other ? "otherLanguage" : "listLanguage";
    }

    /** The Trending tab shows one window at a time (OK on the switch). */
    String trendingWindow() {
        return cache.getString("trendingWindow", "day");
    }

    /** The windows there are to choose beside the one on screen. */
    String[] windows() {
        return rated(trendingWindow()) ? RATED : TREND;
    }

    /**
     * Telugu, Hindi and Kannada movies in a list by popularity need pan_min_votes and pan_min_popularity
     * (config.properties; TMDB's crowds there). Malayalam and Tamil keep the plain floors (20 votes left Malayalam
     * with next to nothing), and so do series: next to no Indian series has that many votes.
     */
    private static boolean strict(String language, String kind) {
        return kind.equals("movie") && Arrays.asList("te", "hi", "kn").contains(language);
    }

    void setTrendingWindow(String window) {
        cache.edit().putString("trendingWindow", window).apply();
        chosen();
    }

    /**
     * The Trending tab's lists: trending today, this week, this month and popular overall (TREND), or
     * the best rated of the month, the year and all time (RATED). Pick.window holds the ones a title is in, comma separated.
     */
    static final String[] TREND = {"day", "week", "month", "all"}, RATED = {"r-month", "r-year", "r-all"};
    static final String[] WINDOWS = {"day", "week", "month", "all", "r-month", "r-year", "r-all"};
    private static final int PER_WINDOW = 12, TREND_PAGES = 20;   // a language's titles of today or the week: this many pages of TMDB's list at a go

    static boolean rated(String window) { return window.startsWith("r-"); }

    /** Is `window` one of the comma-separated `windows` ("all" is not "r-all"). */
    private static boolean inWindow(String windows, String window) {
        return ("," + windows + ",").contains("," + window + ",");
    }

    /**
     * The Trending tab: for each of its lists, 24 movies and series (half each when both have enough), all at once so the
     * switch is instant; any language, any service. Today and this week are TMDB's trending lists; this month and
     * popular overall are TMDB's popularity (discover over the past 30 days, /popular); top rated is TMDB's vote average
     * over titles with enough votes (discover over the past 30 days, the past year, or all time). Each title's details
     * come later, card by card (detailTab).
     */
    private void fetchTrending(Tabs.Tab tab, int p, long ageOffset) throws Exception {
        Map<String, Pick> found = new LinkedHashMap<>();
        Set<String> skip = seenKeys();
        List<Pick> old = lists.get(tab.id);
        Map<String, Pick> known = new HashMap<>();
        if (old != null) for (Pick x : old) known.put(key(x), x);
        depths.keySet().removeIf(k -> k.startsWith("trending:"));
        for (String window : WINDOWS) {
            List<List<Pick>> perKind = new ArrayList<>();
            for (String kind : new String[] {"movie", "tv"}) {
                String path = trendingPath(window, kind, null);
                List<Pick> l = new ArrayList<>();
                JSONArray a = get(path).getJSONArray("results");
                for (int i = 0; i < a.length(); i++) add(l, a.getJSONObject(i), kind, a.getJSONObject(i).optString("original_language", ""), false, skip);
                perKind.add(l);
            }
            List<Pick> merged = new ArrayList<>();
            roundRobin(merged, new HashSet<>(), perKind, 2 * PER_WINDOW);
            for (Pick x : merged) place(found, known, x, window);
        }
        List<Pick> list = new ArrayList<>(found.values());
        if (list.isEmpty()) throw new IOException("TMDB returned no recommendations for " + tab.label);
        put(tab, list);
        listAts.put(tab.id, System.currentTimeMillis() - ageOffset);
        fetchedAt.put(tab.id, System.currentTimeMillis());
        period = p;
        fetchedLanguage = Ui.language;
    }

    /**
     * One of the Trending tab's lists on TMDB (a page number can follow); `language`: only that one's titles, or null.
     * Outside English a title gets a fraction of the votes: each list's floor is lower there (measured 2027-01-02: of
     * the month's 32 Tamil films one has 5 votes, so the month's list asks for none: TMDB's popularity orders it).
     */
    private static String trendingPath(String window, String kind, String language) {
        boolean movie = kind.equals("movie"), small = language != null && !language.equals("en");
        String common = "&language=" + lang() + "&include_adult=false" + (Config.HIDE_ANIMATION ? "&without_genres=" + ANIMATION : "")
                + (language == null ? "" : "&with_original_language=" + language);
        String popular = "/discover/" + kind + "?sort_by=popularity.desc&vote_count.gte=", rated = "/discover/" + kind + "?sort_by=vote_average.desc&vote_count.gte=";
        switch (window) {
            case "day": case "week": return "/trending/" + kind + "/" + window + "?language=" + lang();
            case "month": return popular + (small ? 0 : 10) + common + between(movie, -30);
            case "all": return language == null ? "/" + kind + "/popular?language=" + lang()
                    : popular + (strict(language, kind) ? Config.PAN_MIN_VOTES : movie ? 10 : SERIES_MIN_VOTES) + common;
            // Top rated: TMDB's vote average over titles with enough votes (its /top_rated list, and low floors, are
            // taken over by brand-new releases with a few hundred fans' tens).
            case "r-month": return rated + (small ? SERIES_MIN_VOTES : movie ? 200 : 50) + common + between(movie, -30);
            case "r-year": return rated + (small ? movie ? 10 : 5 : movie ? 1000 : 300) + common + between(movie, -365);
            default: return rated + (small ? movie ? 50 : 10 : movie ? 5000 : 2000) + common;
        }
    }

    /** Released (movies) or with an episode aired (series) in the past `days` days, up to today. */
    private static String between(boolean movie, int days) {
        String field = movie ? "primary_release_date" : "air_date";
        return "&" + field + ".gte=" + day(days) + "&" + field + ".lte=" + day(0);
    }

    /** Out (a movie) or on for the first time (a series) between these days from today. */
    private static String premiered(String kind, int from, int to) {
        String field = kind.equals("movie") ? "primary_release_date" : "first_air_date";
        return "&" + field + ".gte=" + day(from) + "&" + field + ".lte=" + day(to);
    }

    /** The New & upcoming tab: per language and kind, this many titles coming out in the next this many days, and as many out in the past this many. */
    private static final int OTHER_SOON = 12, OTHER_SOON_DAYS = 90, OTHER_OUT_DAYS = 60;
    /** The New & upcoming tab's titles' window (Pick.window): not out yet, or just out. */
    static final String SOON = "soon", OUT = "out";
    /** Radarr answered the last time its queue was asked (HomeView asks every 30 s): the home server can be off. */
    static volatile boolean radarrUp;

    /** Radarr's address and key are in config.properties. */
    static boolean radarrSetUp() {
        return !Kids.on() && !Keys.radarrUrl().isEmpty() && !Keys.radarr().isEmpty();   // no downloads in a kids' profile
    }

    /** Set up and answering: what the Download pill, and the Jellyfin tile need. */
    static boolean radarrOn() {
        return radarrSetUp() && radarrUp;
    }

    /** The New & upcoming tab's side: OUT (just released), SOON (coming) or "" for both together. Kept across restarts. */
    String otherWhen() {
        String when = savedWhen();
        return ((TMV.equals(when) || YTS.equals(when)) && !radarrSetUp()) || FAV.equals(when) ? "" : when;   // "fav": Favorites was a side here for a day
    }

    /** The New & upcoming tab's "TamilRock" side: 1TamilMV's newest films, as your Radarr's indexer feed has them. */
    static final String TMV = "tmv";
    private static final String TMV_SITE = "tamilmv";
    /** Its "YTS" side: the films YTS added last, from its own list. Downloading one is Radarr's work, as for any film. */
    static final String YTS = "yts";
    /**
     * Its order: "" as YTS added them, YTS_LATEST only the films out in the last 12 months, YTS_POP the year's most downloaded,
     * YTS_TREND those of them YTS added in the last 30 days. Kept across restarts.
     */
    static final String YTS_LATEST = "latest", YTS_POP = "pop", YTS_TREND = "trend";
    private static final int YTS_TREND_PAGES = 6;   // the year's 300 most downloaded: about 30 of them are a month old or less
    private static final long YTS_NEW_FOR = 365 * 86_400_000L;
    /** YTS's lists by ytsKind(). `lists` has the one shown. */
    private final Map<String, List<Pick>> ytsLists = new ConcurrentHashMap<>();

    String ytsSort() {
        String sort = cache.getString("ytsSort", "");
        return sort.equals(YTS_LATEST) || sort.equals(YTS_POP) || sort.equals(YTS_TREND) ? sort : "";
    }

    /** Which of YTS's lists the order shows: "" as it added them (Latest is that one, narrowed), YTS_POP, YTS_TREND. */
    private String ytsKind() {
        String sort = ytsSort();
        return sort.equals(YTS_LATEST) ? "" : sort;
    }

    void setYtsSort(String sort) {
        String was = ytsKind();
        List<Pick> shown = lists.get(YTS);
        cache.edit().putString("ytsSort", sort).apply();
        String kind = ytsKind();
        if (!was.equals(kind)) {
            if (shown != null) ytsLists.put(was, shown);
            List<Pick> other = ytsLists.get(kind);
            if (other == null) lists.remove(YTS);
            else lists.put(YTS, other);
            listAts.remove(YTS);   // asked now
        }
        chosen();
    }

    private List<Pick> ytsList(String kind) {
        List<Pick> l = ytsLists.get(kind);
        return l != null || !kind.equals(ytsKind()) ? l : lists.get(YTS);
    }

    private void ytsPut(String kind, List<Pick> list) {
        ytsLists.put(kind, list);
        if (kind.equals(ytsKind())) lists.put(YTS, list);
    }

    /** The answer to the last fetch of that feed (Radarr.OK…). */
    private volatile int torrentsState = Radarr.OK;
    private volatile boolean ytsFailed;

    int torrentsState() { return torrentsState; }

    /** YTS didn't answer the last time its list was asked. */
    boolean ytsFailed() { return ytsFailed; }

    /**
     * What the quality filter offers. YTS: its three sizes, which it can be asked for (every film there is an HD or a disc
     * copy, and a first page seldom has a 4K one). TamilRockz: the copies and 4K, those the list shown has now.
     */
    List<String> copyChoices() {
        List<Pick> feed = lists.get(otherWhen());
        if (feed == null || feed.isEmpty()) return new ArrayList<>();
        if (YTS.equals(otherWhen())) return new ArrayList<>(Arrays.asList(Releases.YTS_SIZES));
        List<String> out = new ArrayList<>(Arrays.asList(Releases.CAM, Releases.HD, Releases.BLURAY, Releases.UHD));
        out.removeIf(copy -> feed.stream().noneMatch(p -> p.hasCopy(Collections.singletonList(copy))));
        return out;
    }

    /** That filter: copies, comma separated ("HD,BluRay"), or "" for all. One the list no longer has doesn't count. Kept across restarts, one per side. */
    String torrentCopies() {
        List<String> out = copyChoices();
        out.retainAll(Arrays.asList(cache.getString(otherWhen() + "Copies", "").split(",")));
        return String.join(",", out);
    }

    void setTorrentCopies(String copies) {
        cache.edit().putString(otherWhen() + "Copies", copies).apply();
        chosen();
    }

    /** New & upcoming is showing one of those sides. */
    boolean torrentsOn(Tabs.Tab tab) {
        return tab != null && tab.other && (TMV.equals(otherWhen()) || YTS.equals(otherWhen()));
    }

    /**
     * The feed's films, newest first, each matched to TMDB by its name and year (the same name, or the only answer:
     * a post can use another of the film's names); one TMDB doesn't know, or has no picture of, is left out. Asked every
     * 30 minutes while it is the list shown, else with the other lists, so the row misses no day.
     */
    private final Object tmvLock = new Object();   // the feed's refresh and the row's end both add to the list

    private List<Pick> fetchTorrents(String id) throws IOException {
        Radarr.Result r = Radarr.latest(Keys.radarrUrl(), Keys.radarr());
        torrentsState = r.state;
        if (r.state != Radarr.OK) throw new IOException("Radarr, state " + r.state);
        synchronized (tmvLock) {
            List<Pick> list = torrentsOf(r, id);
            lists.put(id, list);   // here, not after the lock: the row's end must add to this one
            return list;
        }
    }

    private List<Pick> torrentsOf(Radarr.Result r, String id) throws IOException {
        Map<String, Pick> known = new HashMap<>();
        List<Pick> old = lists.get(id), list = new ArrayList<>();
        if (old != null) for (Pick p : old) known.put(key(p), p);
        Map<String, Releases.Post> posts = new HashMap<>();
        addPosts(Releases.latest(r.rows, TMV_SITE), known, posts, list, true);
        int fresh = list.size();
        // The feed holds about five days and has no second page: what it showed before stays in the row, after the newer ones.
        if (old != null) for (Pick p : old) if (list.size() < POOL_MAX && !posts.containsKey(key(p))) list.add(p);
        newestFirst(list);
        AppLog.w("tamilrock: " + fresh + " films in the feed, " + (list.size() - fresh) + " kept from before");
        return list;
    }

    /** Adds the posts' films to `list`, each matched to TMDB. `again`: a film of `known` is read again (the feed); otherwise it is passed over. */
    private void addPosts(List<Releases.Post> found, Map<String, Pick> known, Map<String, Releases.Post> posts, List<Pick> list, boolean again) throws IOException {
        long now = System.currentTimeMillis();
        for (Releases.Post post : found) {
            if (list.size() >= POOL_MAX) break;
            String ck = "tmv:" + Titles.plain(post.name) + ":" + post.year;
            int tmdb = cache.getInt(ck, 0);
            Pick p = tmdb > 0 ? known.get("movie:" + tmdb) : null;
            if (p != null && !again && !posts.containsKey(key(p))) continue;
            if (p == null) {
                try {
                    JSONArray a = get("/search/movie?query=" + URLEncoder.encode(post.name, "UTF-8") + "&year=" + post.year + "&include_adult=false").getJSONArray("results");
                    JSONObject o = a.length() == 1 ? a.getJSONObject(0) : null;
                    String want = Titles.plain(post.name);
                    for (int i = 0; o == null && i < a.length(); i++) {
                        JSONObject x = a.getJSONObject(i);
                        if (want.equals(Titles.plain(x.optString("title"))) || want.equals(Titles.plain(x.optString("original_title")))) o = x;
                    }
                    String backdrop = o == null ? "" : o.optString("backdrop_path", "");
                    if (backdrop.isEmpty() || "null".equals(backdrop)) {
                        AppLog.w("tamilrock: TMDB has no “" + post.name + "” (" + post.year + ")" + (o == null ? "" : " with a picture"));
                        continue;
                    }
                    p = pick(o, "movie", "", backdrop);
                    cache.edit().putInt(ck, p.id).apply();
                    if (known.containsKey(key(p))) {   // the one on the card: it is filled in place
                        p = known.get(key(p));
                        if (!again && !posts.containsKey(key(p))) continue;
                    }
                } catch (org.json.JSONException e) {
                    throw new IOException(e);
                }
            }
            Releases.Post first = posts.get(key(p));
            if (first == null) {
                posts.put(key(p), first = post);
                list.add(p);
            } else {   // the same film under its name in another language: one card, newest post's age
                for (String l : post.languages) if (!first.languages.contains(l)) first.languages.add(l);
                for (String res : post.resolutions) if (!first.resolutions.contains(res)) first.resolutions.add(res);
            }
            p.window = TMV;
            p.torrent = String.join(", ", first.languages) + "|" + first.source + "|" + String.join(", ", first.resolutions);
            p.postedAt = first.hours < 0 ? 0 : now - (long) (first.hours * 3_600_000);
            p.feedLine = null;
        }
    }

    /**
     * The feed is the site's newest hundred posts (about ten films), so the row's end asks Prowlarr for more: the indexer
     * searched for one of these words at a time (each answers about a hundred posts again, in 20 to 140 s), the next
     * word when one brought no new film. From the first word again the next day. With a language or a copy chosen the
     * words are those ("Tamil 2026", or "BluRay"), so the site is asked for what the filter wants, not just narrowed.
     * shortcut: Prowlarr's address and key come from config.properties only; a Connected Services field when someone else needs it.
     */
    private static final String[] TMV_WORDS = {"", "-1", "WEB-DL", "BluRay", "HDRip", "PreDVD", "Tamil", "Telugu", "Malayalam", "Hindi"};   // "": this year, "-1": the last

    /** A feed's films, newest post first (one without a date last): what a filter's search brought goes among the others. */
    private static void newestFirst(List<Pick> list) {
        Collections.sort(list, (x, y) -> Long.compare(y.postedAt, x.postedAt));
    }

    /** The words to ask 1TamilMV for, in order: the chosen languages with this year and the two before, else the chosen copies, else TMV_WORDS. */
    private List<String> tmvWords(Tabs.Tab tab) {
        int year = Calendar.getInstance().get(Calendar.YEAR);
        List<String> out = new ArrayList<>(), sources = new ArrayList<>();
        for (String copy : torrentCopies().split(",")) {
            if (copy.equals(Releases.CAM)) sources.add("PreDVD");
            if (copy.equals(Releases.HD)) Collections.addAll(sources, "WEB-DL", "HDRip");
            if (copy.equals(Releases.BLURAY)) sources.add("BluRay");
        }
        for (String code : tabLanguages(tab).split(",")) {
            if (code.isEmpty()) continue;
            String language = Languages.name(code);
            // Measured: "Tamil 2026" answers 18 films, "Tamil WEB-DL" none: a copy chosen too is left to the row's own filter.
            Collections.addAll(out, language + " " + year, language + " " + (year - 1), language + " " + (year - 2), language);
        }
        if (out.isEmpty()) out.addAll(sources);
        if (out.isEmpty()) for (String word : TMV_WORDS) out.add(word.isEmpty() ? "" + year : word.equals("-1") ? "" + (year - 1) : word);
        return out;
    }

    private void moreTorrents(Tabs.Tab tab, String rk) {
        final List<String> words = tmvWords(tab);
        final String wk = "tmvWord:" + System.currentTimeMillis() / 86_400_000L + ":" + tabLanguages(tab) + "|" + torrentCopies();   // each filter has its own words
        if (Keys.prowlarrUrl().isEmpty() || Keys.prowlarr().isEmpty() || cache.getInt(wk, 0) >= words.size()) return;
        List<Pick> l = lists.get(TMV);
        if (l == null || l.isEmpty() || l.size() >= POOL_MAX || fitting(tab).size() >= ROW_MAX) return;
        Long at = dry.get(rk);
        long now = System.currentTimeMillis();
        if (at != null && now - at < DRY_WAIT && now >= at) return;
        if (!extending.add(rk)) return;
        rowIo.execute(() -> {
            try {
                int added = 0;
                for (int i = cache.getInt(wk, 0); added == 0 && i < words.size(); cache.edit().putInt(wk, ++i).apply()) {
                    String word = words.get(i);
                    Radarr.Result r = Radarr.find(Keys.prowlarrUrl(), Keys.prowlarr(), TMV_SITE, URLEncoder.encode(word, "UTF-8"));
                    if (r.state != Radarr.OK) throw new IOException("Prowlarr, state " + r.state);
                    synchronized (tmvLock) {
                        List<Pick> list = new ArrayList<>(lists.get(TMV));
                        Map<String, Pick> known = new HashMap<>();
                        for (Pick p : list) known.put(key(p), p);
                        int before = list.size();
                        addPosts(Releases.latest(r.rows, TMV_SITE), known, new HashMap<>(), list, false);
                        added = list.size() - before;
                        newestFirst(list);
                        lists.put(TMV, list);
                    }
                    AppLog.w("tamilrock: “" + word + "” brought " + added + " more films");
                }
                if (added > 0) {
                    notifyListeners();
                    detailTab(Tabs.TORRENTS);
                    save();
                }
            } catch (Exception e) {
                dry.put(rk, System.currentTimeMillis() - DRY_WAIT + 60_000L);   // the computer didn't answer: a minute
                AppLog.w("more cards for tmv: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            } finally {
                extending.remove(rk);
                notifyListeners();
            }
        });
    }

    private static final String[] YTS_HOSTS = {"https://movies-api.accel.li", "https://yts.lt"};   // the address its answers name, then its site (which redirects to today's)
    private static final int YTS_PAGE = 50;   // the most it gives at once
    private static final int YTS_SCAN = 20, YTS_DEEP = 200;   // pages read at once for a filter, and the furthest page (10,000 films back)

    /** A page of YTS's list, newest first, or of its most downloaded (`pop`). Its addresses change: the next one when one doesn't answer. */
    private static List<Releases.Post> ytsFilms(int page, boolean pop, String size) throws IOException {
        IOException last = null;
        for (String host : YTS_HOSTS) {
            HttpURLConnection c = (HttpURLConnection) new URL(host + "/api/v2/list_movies.json?" + Releases.ytsQuery(pop, size, System.currentTimeMillis()) + "&limit=" + YTS_PAGE + "&page=" + page).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "FreeMyTV/1.0 (Android TV)");
            try {
                int code = c.getResponseCode();
                if (code != 200) throw new IOException("YTS returned HTTP " + code);
                return Releases.yts(read(c.getInputStream()), System.currentTimeMillis());
            } catch (IOException e) {
                last = e;
            } catch (IllegalArgumentException e) {   // a provider's block page
                last = new IOException("YTS sent an answer I couldn't read");
            } finally {
                c.disconnect();
            }
        }
        throw last;
    }

    /**
     * Those films as cards, in their order, each once: one of `known` (the row's, by key) as it is, another matched to
     * TMDB by its IMDb id. One TMDB doesn't know, or has no picture of, is left out and asked again the next day.
     */
    private List<Pick> ytsPicks(List<Releases.Post> films, Map<String, Pick> known) throws IOException {
        long now = System.currentTimeMillis();
        int day = (int) (now / 86_400_000L);
        List<Pick> out = new ArrayList<>();
        Set<String> have = new HashSet<>();
        for (Releases.Post film : films) {
            String ck = "yts:" + film.imdb;
            int tmdb = cache.getInt(ck, 0);
            if (tmdb == -day) continue;
            Pick p = tmdb > 0 ? known.get("movie:" + tmdb) : null;
            if (p == null) {
                try {
                    JSONArray a = get("/find/" + film.imdb + "?external_source=imdb_id").optJSONArray("movie_results");
                    JSONObject o = a != null && a.length() > 0 ? a.getJSONObject(0) : null;
                    String backdrop = o == null ? "" : o.optString("backdrop_path", "");
                    if (backdrop.isEmpty() || "null".equals(backdrop)) {
                        cache.edit().putInt(ck, -day).apply();
                        AppLog.w("yts: TMDB has no “" + film.name + "” (" + film.year + ")" + (o == null ? "" : " with a picture"));
                        continue;
                    }
                    p = pick(o, "movie", "", backdrop);
                    cache.edit().putInt(ck, p.id).apply();
                    if (known.containsKey(key(p))) p = known.get(key(p));
                } catch (org.json.JSONException e) {
                    throw new IOException(e);
                }
            }
            if (!have.add(key(p))) continue;
            p.window = YTS;
            p.torrent = "|" + film.source + "|" + String.join(", ", film.resolutions);   // no languages: the card says the film's own
            p.postedAt = film.hours < 0 ? 0 : now - (long) (film.hours * 3_600_000);
            p.feedLine = null;
            out.add(p);
        }
        return out;
    }

    /** YTS's newest page, then what the row held before (its later pages, and films that left the first). */
    private List<Pick> fetchYts(String id) throws IOException {
        List<Releases.Post> films;
        String kind = ytsKind();
        boolean pop = !kind.isEmpty(), trend = kind.equals(YTS_TREND);
        try {
            films = ytsFilms(1, pop, "");
            for (int page = 2; trend && page <= YTS_TREND_PAGES; page++) films.addAll(ytsFilms(page, true, ""));
            if (trend) Releases.ytsTrending(films);
            ytsFailed = false;
        } catch (IOException e) {
            ytsFailed = true;
            throw e;
        }
        synchronized (tmvLock) {
            Map<String, Pick> known = new HashMap<>();
            List<Pick> old = ytsList(kind);
            if (old != null) for (Pick p : old) known.put(key(p), p);
            List<Pick> list = ytsPicks(films, known);
            int fresh = list.size();
            Set<String> have = new HashSet<>();
            for (Pick p : list) have.add(key(p));
            // shortcut: past POOL_MAX the oldest go, a filter's finds first; give each filter its own list if that shows.
            if (old != null && !trend) for (Pick p : old) if (list.size() < POOL_MAX && have.add(key(p))) list.add(p);   // Trending is read whole each time: a film a month old leaves
            if (!pop) newestFirst(list);   // the most downloaded stay in YTS's order
            ytsPut(kind, list);   // here, not after the lock: the row's end must add to this one
            AppLog.w("yts: " + fresh + " films " + (trend ? "trending" : "on its first" + (pop ? " most downloaded" : "") + " page") + ", " + (list.size() - fresh) + " kept from before");
            if (kind.equals(ytsKind())) return list;
        }
        return fetchYts(id);   // the other order was chosen meanwhile
    }

    /**
     * The row's end asks YTS for its next pages, until one brings a film the row doesn't have. YTS can't be asked for a
     * language or a copy, so with one chosen its pages are read on (YTS_SCAN at a time, one request each) and only the
     * films that fit go to TMDB: Tamil is about one film in 150 there. Each filter remembers the page it reached.
     */
    private void moreYts(Tabs.Tab tab, String rk) {
        List<Pick> l = lists.get(YTS);
        if (l == null || l.isEmpty() || l.size() >= POOL_MAX || fitting(tab).size() >= ROW_MAX) return;
        final String kind = ytsKind();
        if (kind.equals(YTS_TREND)) return;   // its list is whole
        Long at = dry.get(rk);
        long now = System.currentTimeMillis();
        if (at != null && now - at < DRY_WAIT && now >= at) return;
        if (!extending.add(rk)) return;
        final List<String> only = new ArrayList<>(), copies = new ArrayList<>();
        for (String code : tabLanguages(tab).split(",")) if (!code.isEmpty()) only.add(code);
        for (String copy : torrentCopies().split(",")) if (!copy.isEmpty()) copies.add(copy);
        final boolean pop = !kind.isEmpty(), latest = YTS_LATEST.equals(ytsSort());
        final boolean filtered = !only.isEmpty() || !copies.isEmpty() || latest;
        final int year = Calendar.getInstance().get(Calendar.YEAR);
        final String pk = "ytsPage:" + (pop ? "pop" + year + ":" : latest ? "latest:" : "") + String.join(",", only) + "|" + String.join(",", copies);
        rowIo.execute(() -> {
            try {
                int added = 0, page = cache.getInt(pk, 1), from = page;
                boolean end = false;
                for (int tries = 0; !end && added < (filtered ? CARDS : 1) && tries < (filtered ? YTS_SCAN : 4); tries++) {   // unfiltered: after a restart the first pages are the row's own
                    List<Releases.Post> films = ytsFilms(page + 1, pop, copies.size() == 1 ? copies.get(0) : "");   // one size: YTS can be asked for it
                    end = films.isEmpty() || page + 1 >= YTS_DEEP;
                    films.removeIf(f -> (latest && f.year < year - 1) || (!only.isEmpty() && Collections.disjoint(only, f.languages)) || (!copies.isEmpty() && Collections.disjoint(copies, f.resolutions)));
                    int before = added;
                    synchronized (tmvLock) {
                        List<Pick> list = new ArrayList<>(ytsList(kind));
                        Map<String, Pick> known = new HashMap<>();
                        for (Pick p : list) known.put(key(p), p);
                        for (Pick p : ytsPicks(films, known)) {
                            if (list.size() >= POOL_MAX || known.containsKey(key(p))) continue;
                            list.add(p);
                            added++;
                        }
                        if (!pop) newestFirst(list);
                        ytsPut(kind, list);
                    }
                    cache.edit().putInt(pk, ++page).apply();
                    if (added > before) notifyListeners();   // the cards as they are found
                }
                AppLog.w("yts: pages " + (from + 1) + " to " + page + (filtered ? " for " + pk.substring(8) : "") + " brought " + added + " more films");
                if (added > 0) {
                    detailTab(Tabs.YTS);
                    save();
                }
                if (end) dry.put(rk, System.currentTimeMillis());
            } catch (Exception e) {
                dry.put(rk, System.currentTimeMillis() - DRY_WAIT + 60_000L);   // no answer: a minute
                AppLog.w("more cards for yts: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            } finally {
                extending.remove(rk);
                notifyListeners();
            }
        });
    }

    String savedWhen() {
        return cache.getString("otherWhen", "");
    }

    void setOtherWhen(String when) {
        cache.edit().putString("otherWhen", when).apply();
        chosen();
    }

    /** What the My list tab shows: one of these or FAV (your favorites), or "" for the watchlist and the library together. Kept across restarts. */
    static final String WATCH = "watch", LIBRARY = "library";

    String listSide() {
        String side = cache.getString("listSide", "");
        return side.equals(FAV) || (JellyfinUser.on() && (side.equals(WATCH) || side.equals(LIBRARY))) ? side : "";
    }

    void setListSide(String side) {
        cache.edit().putString("listSide", side).apply();
        chosen();
    }

    /**
     * The New & upcoming tab: the most popular movies and new series in each of its languages out in the past OTHER_OUT_DAYS
     * days and coming out in the next OTHER_SOON_DAYS (the dates on the card come with the details), one of each in turn so
     * a row shows them all; its filters pick a side, a kind and languages. An upcoming card opens the info page
     * (trailer, "Remind me": your TMDB watchlist).
     */
    private void fetchOther(Tabs.Tab tab, int p, long ageOffset) throws Exception {
        Set<String> skip = seenKeys();
        depths.keySet().removeIf(k -> k.startsWith("other:"));
        List<Pick> old = lists.get(tab.id);
        Map<String, Pick> known = new HashMap<>();
        if (old != null) for (Pick x : old) known.put(key(x), x);
        String common = "&language=" + lang() + "&include_adult=false&sort_by=popularity.desc" + (Config.HIDE_ANIMATION ? "&without_genres=" + ANIMATION : "");
        List<List<Pick>> groups = new ArrayList<>();
        for (String language : tab.languages) {
            for (String kind : tab.kinds()) for (String window : new String[] {OUT, SOON}) {
                List<Pick> l = new ArrayList<>();
                String dates = window.equals(OUT) ? premiered(kind, -OTHER_OUT_DAYS, 0) : premiered(kind, 1, OTHER_SOON_DAYS);
                JSONArray a = get("/discover/" + kind + "?with_original_language=" + language + common + dates).getJSONArray("results");
                for (int i = 0; i < a.length() && l.size() < OTHER_SOON; i++) add(l, a.getJSONObject(i), kind, language, false, skip);
                for (Pick x : l) x.window = window;
                groups.add(l);
            }
        }
        List<Pick> list = new ArrayList<>();
        roundRobin(list, new HashSet<>(), groups, 4 * OTHER_SOON * tab.languages.length);
        if (list.isEmpty()) throw new IOException("TMDB returned no recommendations for " + tab.label);
        for (int i = 0; i < list.size(); i++) {
            Pick x = list.get(i), k = known.get(key(x));
            // keeps its details (not one that came out since: its card said "Coming"; nor one to come without a trailer: its teaser may be out by now)
            if (k != null && k.detailed && x.window.equals(k.window) && !(k.trailer == null && x.window.equals(SOON))) {
                k.popularity = x.popularity;
                list.set(i, x = k);
            }
            x.other = x.window.equals(SOON);
        }
        put(tab, list);
        listAts.put(tab.id, System.currentTimeMillis() - ageOffset);
        fetchedAt.put(tab.id, System.currentTimeMillis());
        period = p;
        fetchedLanguage = Ui.language;
    }

    private boolean fetchMyList(Tabs.Tab tab) {
        String id = tab.id;
        if (myListInBackoff(id)) return false;
        List<Pick> list;
        try {
            list = tab.library ? fetchLibrary(id) : tab.torrents ? YTS.equals(id) ? fetchYts(id) : fetchTorrents(id) : tab.favorites ? fetchFavorites(id) : fetchWatchlist(id);
        } catch (IOException | RuntimeException e) {
            boolean again = myListFailedAt.put(id, android.os.SystemClock.elapsedRealtime()) != null;
            listAts.remove(id);
            if (tab.library) libraryState = e instanceof Jellyfin.Failure ? ((Jellyfin.Failure) e).state : Jellyfin.ERROR;
            if (tab.torrents) notifyListeners();   // the row says why it is empty
            if ((tab.library || tab.torrents) && again) return false;   // the computer is still off: said once
            AppLog.w("recommendations: " + id + ": " + e);
            return false;
        }
        lists.put(id, list);
        long now = System.currentTimeMillis();
        listAts.put(id, now);
        fetchedAt.put(id, now);
        myListFailedAt.remove(id);
        return true;
    }

    private List<Pick> fetchWatchlist(String id) throws IOException {
        List<Pick> list = new ArrayList<>();
        Map<String, Pick> known = known(id);
        List<String> keys = new ArrayList<>(Account.watchlist(context));
        for (int i = keys.size() - 1; i >= 0 && list.size() < ROW_MAX; i--) {
            Pick p = mine(keys.get(i), known, Rows.WATCH);
            if (p != null) list.add(p);
        }
        return list;
    }

    private Map<String, Pick> known(String id) {
        Map<String, Pick> known = new HashMap<>();
        List<Pick> old = lists.get(id);
        if (old != null) for (Pick p : old) known.put(key(p), p);
        return known;
    }

    /** One of your own titles by its key: the one the list had, else asked from TMDB; null without a picture (logged). */
    private Pick mine(String k, Map<String, Pick> known, String window) throws IOException {
        Pick p = known.get(k);
        try {
            // Cards without a backdrop cannot finish loading. Keep animation: this is the person's own list.
            if (p == null) {
                int colon = k.indexOf(':');
                String kind = k.substring(0, colon);
                JSONObject o = get("/" + kind + "/" + k.substring(colon + 1) + "?language=" + lang());
                String backdrop = o.optString("backdrop_path", "");
                if (!Rows.watchlistHasArt(backdrop)) throw new IllegalArgumentException("missing backdrop");
                p = pick(o, kind, "", backdrop);
                if (!k.equals(key(p))) throw new IllegalArgumentException("unexpected title id");
                p.window = window;
            } else if (!Rows.watchlistHasArt(p.backdrop)) {
                throw new IllegalArgumentException("missing backdrop");
            }
            return p;
        } catch (HttpError | org.json.JSONException | RuntimeException e) {
            AppLog.w(window + " " + k + ": " + e);
            return null;
        }
    }

    // MARK: - Favorites: what you hearted, and what you rated as watched

    /** The My list tab's "Favorites" side, between the watchlist and the library. */
    static final String FAV = "fav";
    /** Its "show" filter: "" (hearted, or rated Good and up), these, or SHOW_ALL (everything you rated as watched). */
    static final String SHOW_HEARTS = "fav", SHOW_TOP = "top", SHOW_ALL = "all";
    /** Its order: "" (newest in the list first), your rating, the newest release, the best rated. */
    static final String SORT_MINE = "mine", SORT_NEW = "new", SORT_RATED = "imdb";
    // shortcut: the newest FAV_MAX titles only (every heart first), each asked from TMDB once; page it when someone has more.
    private static final int FAV_MAX = 150;

    boolean favoritesOn(Tabs.Tab tab) {
        return tab != null && tab.watchlist && FAV.equals(listSide());
    }

    /** The list a tab shows in place of its own (New & upcoming: TMV or YTS; My list: FAV), or null. */
    private String side(Tabs.Tab tab) {
        return torrentsOn(tab) ? otherWhen() : favoritesOn(tab) ? FAV : null;
    }

    String favShow() { return cache.getString("favShow", ""); }

    String favSort() { return cache.getString("favSort", ""); }

    void setFavShow(String show) {
        cache.edit().putString("favShow", show).apply();
        chosen();
    }

    void setFavSort(String sort) {
        cache.edit().putString("favSort", sort).apply();
        chosen();
    }

    /** You hearted or rated a title: the list takes it in now. Nothing before the side was ever opened. */
    void favoritesChanged() {
        if (!lists.containsKey(FAV)) return;
        listAts.remove(FAV);
        refreshIfStale();
    }

    private List<Pick> fetchFavorites(String id) throws IOException {
        List<Pick> list = new ArrayList<>();
        Map<String, Pick> known = known(id);
        int asked = 0;
        for (String k : Account.mine(context)) {
            if (list.size() >= FAV_MAX) break;
            boolean had = known.containsKey(k);
            Pick p = mine(k, known, FAV);
            if (p == null) continue;
            if (!had) loadScores(p);   // IMDb's rating, where a row asked for it before: the "best rated" order
            list.add(p);
            if (!had && ++asked % 8 == 0) {   // a first fetch asks TMDB for every title: the row fills as they come
                lists.put(id, new ArrayList<>(list));
                notifyListeners();
            }
        }
        return list;
    }

    /** That list as its filters and its order have it; each title says whether it is hearted, your rating and when it joined. */
    private List<Pick> favorites(Tabs.Tab tab) {
        List<Pick> list = new ArrayList<>(), source = lists.get(FAV);
        if (source == null) return list;
        String show = favShow(), sort = favSort(), only = tabKind(tab), genres = tabGenres(tab);
        Set<String> hearts = Account.favorites(context);
        for (Pick p : source) {
            String k = key(p);
            p.fav = hearts.contains(k);
            p.myRating = Account.watchedRating(context, k);
            p.addedAt = Account.addedAt(context, k);
            boolean top = p.myRating >= Outbox.TOP_RATING;
            if (show.equals(SHOW_HEARTS) ? !p.fav : show.equals(SHOW_TOP) ? !top : show.equals(SHOW_ALL) ? !p.fav && p.myRating == 0 : !p.fav && !top) continue;
            if (!only.isEmpty() && !only.equals(p.kind)) continue;
            if (!Genres.fits(genres, p.kind, p.features)) continue;
            list.add(p);
        }
        list = Rows.filterListLanguage(list, tabLanguages(tab), p -> p.lang);
        java.util.Comparator<Pick> newest = (a, b) -> Long.compare(b.addedAt, a.addedAt);
        list.sort(sort.equals(SORT_MINE) ? java.util.Comparator.comparingInt((Pick p) -> -p.myRating).thenComparing(newest)
                : sort.equals(SORT_NEW) ? (a, b) -> Long.compare(b.releasedAt, a.releasedAt)
                : sort.equals(SORT_RATED) ? (a, b) -> Double.compare(b.imdb > 0 ? b.imdb : b.score, a.imdb > 0 ? a.imdb : a.score)
                : newest);
        return list;
    }

    private static final int LIBRARY_MAX = 40;
    private static final long LIBRARY_EVERY = 30 * 60_000L, LIBRARY_WAIT = 5 * 60_000L;   // opening the tab asks sooner (HomeView)
    /** The answer to the last fetch of My library (Jellyfin.OK…). */
    private volatile int libraryState = Jellyfin.OK;

    int libraryState() { return libraryState; }

    /** My library was fetched, whatever it holds. */
    boolean libraryFetched() { return lists.containsKey(LIBRARY) && libraryState == Jellyfin.OK; }

    /** Another server, another user, or none any more: what was saved from the last one goes. */
    private void libraryChanged() {
        int source = JellyfinUser.source();
        if (source == cache.getInt("librarySource", 0)) return;
        cache.edit().putInt("librarySource", source).apply();
        lists.remove(LIBRARY);
        listAts.remove(LIBRARY);
        fetchedAt.remove(LIBRARY);
        myListFailedAt.remove(LIBRARY);
        libraryState = Jellyfin.OK;
    }

    /**
     * What was added to your Jellyfin last. A title TMDB knows gets its details as any other (Jellyfin's pictures until
     * then); another keeps Jellyfin's own name and picture.
     */
    private List<Pick> fetchLibrary(String id) throws IOException {
        int source = JellyfinUser.source();
        String user = Keys.jellyfinUser();
        List<Pick> list = new ArrayList<>();
        Map<String, Pick> known = new HashMap<>();
        List<Pick> old = lists.get(id);
        if (old != null) for (Pick p : old) known.put(key(p), p);
        Set<String> have = new HashSet<>();
        for (Jellyfin.Item it : Jellyfin.recent(Keys.jellyfinUrl(), Keys.jellyfin(), user, LIBRARY_MAX)) {
            boolean tmdb = it.tmdb > 0;
            Pick p = new Pick();
            p.kind = it.type.equals("Series") ? "tv" : "movie";
            p.id = tmdb ? it.tmdb : -1 - (it.id.hashCode() & 0x3FFFFFFF);
            if (!have.add(key(p))) continue;   // a second copy
            if (Kids.on() && (!tmdb || !Kids.check(this, key(p)))) continue;
            if (known.containsKey(key(p))) p = known.get(key(p));   // the one on the card: it is filled in place
            if (tmdb && (p.lang.isEmpty() || p.features.isEmpty())) {   // the language and genre filters can't wait for the details
                try {
                    JSONObject o = get("/" + p.kind + "/" + p.id);
                    p.lang = o.optString("original_language");
                    p.features = genres(o);
                } catch (IOException | org.json.JSONException e) {
                    AppLog.w("library " + key(p) + ": " + e.getMessage());
                }
            }
            if (!tmdb || !p.detailed) {
                p.title = it.name;
                p.year = it.year;
                p.backdrop = tmdb ? chosen(p.kind, p.id, it.wide) : it.wide;
                p.poster = it.poster;
                if (!tmdb) {
                    List<String> parts = new ArrayList<>();
                    if (p.kind.equals("tv")) parts.add(Ui.tr("Series"));
                    if (it.year > 0) parts.add(String.valueOf(it.year));
                    long minutes = it.duration / 60_000;
                    if (minutes > 0) parts.add(minutes >= 60 ? Ui.trf("{h}h {m}m", "h", minutes / 60, "m", minutes % 60) : Ui.trf("{m}m", "m", minutes));
                    parts.add("Jellyfin");
                    p.meta = String.join(" \u00b7 ", parts);
                    p.detailed = true;
                }
            }
            p.jellyfin = it.id;
            list.add(p);
        }
        if (source != JellyfinUser.source()) throw new IOException("another Jellyfin was set meanwhile");
        for (String what : failed.keySet()) if (what.startsWith("i:/jf-")) failed.remove(what);   // it answers: its pictures may come now
        libraryState = Jellyfin.OK;
        return list;
    }

    private static void place(Map<String, Pick> found, Map<String, Pick> known, Pick x, String window) {
        Pick have = found.get(key(x));
        if (have == null) {
            Pick k = known.get(key(x));
            if (k != null && k.detailed) {
                k.popularity = x.popularity;
                x = k;
            }
            x.window = window;
            found.put(key(x), x);
        } else if (!inWindow(have.window, window)) {
            have.window += "," + window;
        }
    }

    /** One from each list in turn (the lists' own order kept), without repeats, up to `max`. */
    private static void roundRobin(List<Pick> out, Set<String> seen, List<List<Pick>> lists, int max) {
        boolean more = true;
        for (int i = 0; more && out.size() < max; i++) {
            more = false;
            for (List<Pick> l : lists) {
                if (i < l.size()) {
                    more = true;
                    if (out.size() < max && seen.add(key(l.get(i)))) out.add(l.get(i));
                }
            }
        }
    }

    /** Language of titles and genres (TMDB's "fr-FR", "zh-CN"…); the services come from the region. */
    static String lang() {
        String lang = Ui.language;
        if (lang.equals("en")) return "en-US";
        if (lang.equals("pt")) return "pt-BR";
        if (lang.equals("es")) return "ES".equals(java.util.Locale.getDefault().getCountry()) ? "es-ES" : "es-MX";
        if (lang.equals("de")) return "de-DE";   // TMDB's de-AT and de-CH have few translations of their own
        if (lang.indexOf('-') > 0) return lang;
        return lang + "-" + Ui.locale().getCountry();
    }

    /** The date `offset` days from today, as "2026-10-19" (negative = in the past). */
    private static String day(int offset) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, offset);
        return String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    /** Rated (👎 too) or favorited on TMDB, or seen by the profile: never fetched into a list. */
    private Set<String> seenKeys() {
        Set<String> out = new HashSet<>(Account.seen(context));
        out.addAll(ProfileStore.get(context).seen);
        return out;
    }

    /** How many unseen titles a discover query should yield (half a tab's list for one language and kind). */
    private static final int PER_QUERY = 18, MAX_PAGES = 3;

    /**
     * The query's results, page after page (MAX_PAGES at most) until PER_QUERY unseen titles are in: TMDB's first page
     * has 20, and once you've rated many of them the tab ran dry (Tamil series showed 2 cards).
     */
    private void pages(List<Pick> out, String query, String kind, String language, boolean strict, Set<String> skip) throws Exception {
        for (int page = 1, total = 1; page <= total && page <= MAX_PAGES && out.size() < PER_QUERY; page++) {
            JSONObject r = get(query + "&page=" + page);
            total = r.optInt("total_pages", 1);
            JSONArray a = r.getJSONArray("results");
            for (int i = 0; i < a.length(); i++) add(out, a.getJSONObject(i), kind, language, strict, skip);
        }
    }

    /** `skip`: the titles you rated or favorited (Account, the profile): left out, so the pool refills as you rate instead of shrinking. */
    private static void add(List<Pick> list, JSONObject o, String kind, String language, boolean pan, Set<String> skip) {
        String backdrop = o.optString("backdrop_path", "");
        if (backdrop.isEmpty() || "null".equals(backdrop)) return;
        if (skip.contains(kind + ":" + o.optInt("id"))) return;
        if (Config.HIDE_ANIMATION && animated(o)) return;
        if (pan && o.optDouble("popularity", 0) < Config.PAN_MIN_POPULARITY) return;
        list.add(pick(o, kind, language, backdrop));
    }

    private static Pick pick(JSONObject o, String kind, String language, String backdrop) {
        Pick p = new Pick();
        p.id = o.optInt("id");
        p.kind = kind;
        p.title = o.optString(kind.equals("movie") ? "title" : "name");
        p.backdrop = backdrop == null ? null : chosen(kind, p.id, backdrop);
        p.poster = poster(o, null);
        p.lang = o.optString("original_language", language);
        p.popularity = o.optDouble("popularity", 0);
        p.setScore(o.optDouble("vote_average", 0));
        p.releasedAt = date(o.optString(kind.equals("movie") ? "release_date" : "first_air_date"));
        p.features = genres(o);
        return p;
    }

    /** A title's genres as features ("g:28"), from a list ("genre_ids") or its own page ("genres"): the genre filter can't wait for the details. */
    private static List<String> genres(JSONObject o) {
        List<String> out = new ArrayList<>();
        JSONArray ids = o.optJSONArray("genre_ids"), own = o.optJSONArray("genres");
        for (int i = 0; ids != null && i < ids.length(); i++) out.add("g:" + ids.optInt(i));
        for (int i = 0; own != null && i < own.length(); i++) out.add("g:" + own.optJSONObject(i).optInt("id"));
        return out;
    }

    /** "2026-03-14" → epoch ms (0 when empty or odd). */
    static long date(String ymd) {
        try {
            String[] parts = ymd.split("-");
            Calendar cal = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
            cal.clear();
            cal.set(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]) - 1, Integer.parseInt(parts[2]));
            return cal.getTimeInMillis();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static boolean animated(JSONObject o) {
        JSONArray genres = o.optJSONArray("genre_ids");
        for (int i = 0; genres != null && i < genres.length(); i++) if (genres.optInt(i) == ANIMATION) return true;
        return false;
    }

    private static String poster(JSONObject o, String or) {
        String poster = o.optString("poster_path", "");
        return poster.isEmpty() || "null".equals(poster) ? or : poster;
    }

    /** Genre, runtime (or seasons) and the service it's on, among the ones the TV has. */
    private void fetchDetails(Pick p) throws Exception {
        JSONObject o = get("/" + p.kind + "/" + p.id
                + "?language=" + lang() + "&append_to_response=watch/providers,images,credits,keywords,videos,external_ids," + (p.kind.equals("movie") ? "release_dates" : "content_ratings")
                + "&include_image_language=null," + Ui.language.replaceAll("-.*", "") + ",en" + (p.lang.isEmpty() ? "" : "," + p.lang)
                + "&include_video_language=" + p.lang + "," + Ui.language.replaceAll("-.*", "") + ",en,null");   // TMDB answers only the asked languages: a Tamil film's trailer is tagged "ta"
        p.title = title(p, o);
        if (o.has("vote_average")) p.setScore(o.optDouble("vote_average", p.score));
        p.trailer = trailer(o.optJSONObject("videos"));
        JSONObject ids = o.optJSONObject("external_ids");
        String imdb = ids == null ? "" : ids.optString("imdb_id");
        p.imdbId = imdb.startsWith("tt") ? imdb : null;
        features(p, o);
        about(p, o);
        p.poster = poster(o, p.poster);
        String primary = o.optString("backdrop_path", "");
        if ("null".equals(primary)) primary = "";
        String best = keyArt(o.optJSONObject("images"), p.lang);
        p.art = best != null;
        p.logo = p.art ? null : logo(o.optJSONObject("images"), p.lang);
        if (best == null) best = bestBackdrop(o.optJSONObject("images"), primary);
        if (best != null) p.backdrop = best;
        else if (!primary.isEmpty()) p.backdrop = primary;
        choose(p);
        List<String> parts = new ArrayList<>();
        JSONArray genres = o.optJSONArray("genres");
        if (p.kind.equals("tv")) parts.add(Ui.tr("Series"));
        if (genres != null && genres.length() > 0) {
            String name = genres.getJSONObject(0).optString("name");
            parts.add(genre(name));
        }
        p.length = "";
        if (p.kind.equals("movie")) {
            int minutes = o.optInt("runtime");
            if (minutes > 0) p.length = minutes >= 60 ? Ui.trf("{h}h {m}m", "h", minutes / 60, "m", minutes % 60) : Ui.trf("{m}m", "m", minutes);
        } else {
            int seasons = o.optInt("number_of_seasons");
            if (seasons > 0) p.length = Ui.plural("plural|one:{n} season|other:{n} seasons", seasons);
        }
        if (!p.length.isEmpty()) parts.add(p.length);
        long now = System.currentTimeMillis();
        if (p.kind.equals("movie")) releaseDates(p, o);
        boolean coming = p.releasedAt > now || p.inCinemas > now;
        if (coming) {   // not out yet (the Others tab's Upcoming side): its dates instead of a service
            if (p.inCinemas > now) parts.add(Ui.trf("In cinemas {date}", "date", shortDate(p.inCinemas)));
            if (p.streamingAt > now) parts.add(Ui.trf("Streaming {date}", "date", shortDate(p.streamingAt)));
            if (p.inCinemas <= now && p.streamingAt <= now) parts.add(Ui.trf("Coming {date}", "date", shortDate(p.releasedAt)));
        } else if (OUT.equals(p.window) && p.releasedAt > 0) {   // the New & upcoming tab's other side: since when it's out
            parts.add(Ui.trf("Released {date}", "date", shortDate(p.releasedAt)));
        }
        JSONObject wp = o.optJSONObject("watch/providers");
        JSONObject br = wp == null ? null : wp.optJSONObject("results") == null ? null : wp.optJSONObject("results").optJSONObject(Prefs.region());
        p.alts.clear();
        p.elsewhere = p.rentOn = null;
        if (coming) {   // TMDB hands a sequel to come the first film's services (7G Rainbow Colony 2: Sun Nxt)
            br = null;
            p.app = p.pkg = p.link = null;
        }
        for (String offer : new String[] {"flatrate", "free", "ads", "rent", "buy"}) {
            JSONArray flat = br == null ? null : br.optJSONArray(offer);
            boolean streaming = !offer.equals("rent") && !offer.equals("buy");
            for (int i = 0; flat != null && i < flat.length(); i++) {
                String name = flat.getJSONObject(i).optString("provider_name");
                String[] s = streaming ? service(name, flat.getJSONObject(i).optInt("provider_id")) : null;
                if (s == null || !installed(s[2])) {
                    if (name.isEmpty() || name.toLowerCase(Locale.ROOT).contains(" channel")) continue;
                    if (streaming && p.elsewhere == null) p.elsewhere = name;
                    if (!streaming && p.rentOn == null) p.rentOn = name;
                    continue;
                }
                if (p.app == null) {
                    p.app = s[1];
                    p.pkg = s[2];
                } else if (!s[1].equals(p.app)) {   // on another of the TV's services too: "Watch on" lets you pick
                    boolean known = false;
                    for (String[] a : p.alts) known |= a[0].equals(s[1]);
                    if (!known) p.alts.add(new String[] {s[1], s[2]});
                }
            }
        }
        if (p.app != null) parts.add(SERVICE_NAME.get(p.app));
        else if (p.elsewhere != null) {   // a title the TV can't play (search, the Others tab): where it is, and since when
            parts.add(p.elsewhere);
            if (p.streamingAt > 0 && p.streamingAt <= now) parts.add(Ui.trf("since {date}", "date", shortDate(p.streamingAt)));
        } else if (p.rentOn != null) {
            parts.add(Ui.trf("Rent on {service}", "service", p.rentOn));
        }
        p.meta = String.join(" · ", parts);
        p.detailed = true;
    }

    /** What the info page says: synopsis, director or creators, the top 5 of the cast, every genre, the age rating. */
    static void about(Pick p, JSONObject o) {
        p.overview = o.optString("overview", "");
        JSONObject credits = o.optJSONObject("credits");
        List<String> names = new ArrayList<>();
        if (p.kind.equals("movie")) {
            JSONArray crew = credits == null ? null : credits.optJSONArray("crew");
            for (int i = 0; crew != null && i < crew.length(); i++) {
                JSONObject m = crew.optJSONObject(i);
                if (m != null && "Director".equals(m.optString("job")) && !names.contains(m.optString("name"))) names.add(m.optString("name"));
            }
        } else {
            JSONArray by = o.optJSONArray("created_by");
            for (int i = 0; by != null && i < by.length(); i++) names.add(by.optJSONObject(i).optString("name"));
        }
        p.director = String.join(", ", names);
        names.clear();
        JSONArray cast = credits == null ? null : credits.optJSONArray("cast");
        for (int i = 0; cast != null && i < Math.min(5, cast.length()); i++) names.add(cast.optJSONObject(i).optString("name"));
        p.cast = String.join(", ", names);
        names.clear();
        JSONArray genres = o.optJSONArray("genres");
        for (int i = 0; genres != null && i < genres.length(); i++) names.add(genre(genres.optJSONObject(i).optString("name")));
        p.genres = String.join(" · ", names);
        String date = o.optString(p.kind.equals("movie") ? "release_date" : "first_air_date");
        if (date.length() >= 4) {
            try {
                p.year = Integer.parseInt(date.substring(0, 4));
            } catch (NumberFormatException ignored) {
            }
        }
        p.certification = certification(p.kind, o);
    }

    /** "14 Nov 2026" in the TV's language, for the cards' lines. */
    private static String shortDate(long at) {
        return java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, Ui.locale()).format(new java.util.Date(at));
    }

    /**
     * A movie's theatrical (TMDB type 3; 2 is a limited one) and digital (type 4) release dates in your country, else
     * the US, else anywhere: the Others tab says "In cinemas …", "Streaming …" and "since …" from them.
     */
    private static void releaseDates(Pick p, JSONObject o) {
        JSONObject block = o.optJSONObject("release_dates");
        JSONArray results = block == null ? null : block.optJSONArray("results");
        int bestRank = 0;
        for (int i = 0; results != null && i < results.length(); i++) {
            JSONObject r = results.optJSONObject(i);
            if (r == null) continue;
            String country = r.optString("iso_3166_1");
            int rank = country.equals(Prefs.region()) ? 3 : country.equals("US") ? 2 : 1;
            if (rank < bestRank) continue;
            long cinemas = 0, digital = 0;
            JSONArray dates = r.optJSONArray("release_dates");
            for (int j = 0; dates != null && j < dates.length(); j++) {
                JSONObject d = dates.optJSONObject(j);
                if (d == null) continue;
                long at = date(d.optString("release_date", "").substring(0, Math.min(10, d.optString("release_date", "").length())));
                int type = d.optInt("type");
                if (at <= 0) continue;
                if (type == 3) cinemas = at;                           // the wide release
                else if (type == 2 && cinemas == 0) cinemas = at;      // a limited one, until a wide one shows
                else if (type == 4 && (digital == 0 || at < digital)) digital = at;
            }
            if (cinemas == 0 && digital == 0) continue;
            bestRank = rank;
            p.inCinemas = cinemas;
            p.streamingAt = digital;
        }
    }

    /** The age rating in your country (else the US one): a movie's release_dates, a series' content_ratings. */
    private static String certification(String kind, JSONObject o) {
        JSONObject block = o.optJSONObject(kind.equals("movie") ? "release_dates" : "content_ratings");
        JSONArray results = block == null ? null : block.optJSONArray("results");
        String home = "", us = "";
        for (int i = 0; results != null && i < results.length(); i++) {
            JSONObject r = results.optJSONObject(i);
            if (r == null) continue;
            String country = r.optString("iso_3166_1"), rating = "";
            if (kind.equals("movie")) {
                JSONArray dates = r.optJSONArray("release_dates");
                for (int j = 0; dates != null && j < dates.length() && rating.isEmpty(); j++) rating = dates.optJSONObject(j).optString("certification", "");
            } else {
                rating = r.optString("rating", "");
            }
            if (rating.isEmpty()) continue;
            if (country.equals(Prefs.region())) home = rating;
            else if (country.equals("US")) us = rating;
        }
        return home.isEmpty() ? us : home;
    }

    /**
     * The Scorer's features of a title, the same the profile builder (tools/recs/features.py) makes: genres, original
     * language, decade, the top 5 of the cast, the director (movies) or creators (series), keywords, movie or series.
     */
    static void features(Pick p, JSONObject o) throws org.json.JSONException {
        List<String> f = new ArrayList<>();
        JSONArray genres = o.optJSONArray("genres");
        for (int i = 0; genres != null && i < genres.length(); i++) f.add("g:" + genres.getJSONObject(i).optInt("id"));
        p.firstGenre = genres != null && genres.length() > 0 ? "g:" + genres.getJSONObject(0).optInt("id") : "";
        String lang = o.optString("original_language", p.lang);
        if (!lang.isEmpty()) {
            f.add("l:" + lang);
            p.lang = lang;
        }
        String date = o.optString(p.kind.equals("movie") ? "release_date" : "first_air_date");
        if (date.length() >= 4) {
            try {
                f.add("d:" + (Integer.parseInt(date.substring(0, 4)) / 10 * 10));
            } catch (NumberFormatException ignored) {
            }
            if (p.releasedAt == 0) p.releasedAt = date(date);
        }
        if (o.has("popularity")) p.popularity = o.optDouble("popularity", p.popularity);
        JSONObject credits = o.optJSONObject("credits");
        JSONArray cast = credits == null ? null : credits.optJSONArray("cast");
        for (int i = 0; cast != null && i < Math.min(5, cast.length()); i++) {
            String id = "c:" + cast.getJSONObject(i).optInt("id");
            f.add(id);
            if (i == 0) p.leadActor = id;
        }
        if (p.kind.equals("movie")) {
            JSONArray crew = credits == null ? null : credits.optJSONArray("crew");
            for (int i = 0; crew != null && i < crew.length(); i++) {
                if ("Director".equals(crew.getJSONObject(i).optString("job"))) f.add("dir:" + crew.getJSONObject(i).optInt("id"));
            }
        } else {
            JSONArray by = o.optJSONArray("created_by");
            for (int i = 0; by != null && i < by.length(); i++) f.add("dir:" + by.getJSONObject(i).optInt("id"));
        }
        JSONObject kw = o.optJSONObject("keywords");
        JSONArray words = kw == null ? null : kw.optJSONArray(p.kind.equals("movie") ? "keywords" : "results");
        for (int i = 0; words != null && i < words.length(); i++) f.add("k:" + words.getJSONObject(i).optInt("id"));
        f.add("kind:" + p.kind);
        p.features = f;
    }

    /** The Scorer's view of a pick. */
    Scorer.Item item(Pick p) {
        Scorer.Item it = new Scorer.Item();
        it.key = key(p);
        it.title = p.title;
        it.lang = p.lang;
        it.service = serviceName(p);
        it.features = p.features;
        it.firstGenre = p.firstGenre;
        it.leadActor = p.leadActor;
        it.popularity = p.popularity;
        it.releasedAt = p.releasedAt;
        return it;
    }

    private final Scorer.Words words = new Scorer.Words() {
        @Override public String because(String name) { return Ui.trf("Because you like {name}", "name", name); }
        @Override public String directedBy(String name) { return Ui.trf("Directed by {name}", "name", name); }
        @Override public String popularIn(String language) { return Ui.trf("Popular in {language}", "language", Ui.contentLanguage(language)); }
        @Override public String newOn(String service) { return service.isEmpty() ? Ui.tr("New this month") : Ui.trf("New this month on {service}", "service", service); }
        @Override public String watchlist() { return Ui.tr("On your watchlist"); }
    };

    /**
     * Ranks every tab's list with the profile (ProfileStore) and your feedback (Feedback): the Scorer's order, then
     * some variety (at most 2 of a genre and 1 of a lead actor in the top 2 × CARDS). Without a profile, nothing.
     */
    void rankAll() {
        Profile profile = ProfileStore.get(context);
        rankedStamp = profile.builtAt;
        if (profile.isEmpty()) {
            ranked.clear();
            return;
        }
        long now = System.currentTimeMillis();
        Map<String, Double> nudges = Feedback.nudges(context, now);
        Set<String> hidden = Account.seen(context), watchlist = Account.watchlist(context);
        for (Tabs.Tab t : Tabs.all()) {
            if (t.own()) continue;
            List<Pick> l = lists.get(t.id);
            if (l == null) continue;
            List<Scorer.Item> items = new ArrayList<>();
            Map<String, Pick> byKey = new HashMap<>();
            for (Pick p : l) {
                if (!p.detailed) continue;
                items.add(item(p));
                byKey.put(key(p), p);
            }
            List<Scorer.Scored> order = Scorer.diverse(Scorer.rank(items, profile, nudges, hidden, watchlist, now, words), items.size(), 2, 1);
            List<Pick> out = new ArrayList<>();
            for (Scorer.Scored sc : order) {
                Pick p = byKey.get(sc.item.key);
                p.reason = Rows.REC.equals(p.src) && !p.why.isEmpty() ? p.why : sc.reason;
                out.add(p);
            }
            ranked.put(t.id, out);
        }
        notifyListeners();
    }

    /** After a verdict on the TV: ranks again (in the background) so the change shows at once. */
    void rerank() {
        io.execute(this::rankAll);
    }

    /**
     * Without a title in the TV's language TMDB answers with the original one, so a Korean series on a German TV reads
     * "닥터X: 하얀 마피아의 시대". Then the English title, when TMDB has one (one more request, only for those).
     */
    private String title(Pick p, JSONObject o) {
        String field = p.kind.equals("movie") ? "title" : "name";
        String own = o.optString(field, p.title);
        String original = o.optString("original_language");
        String lang = Ui.language.replaceAll("-.*", "");   // TMDB's original_language has no country: "zh", not "zh-CN"
        if (lang.equals("en") || own.isEmpty() || !own.equals(o.optString("original_" + field))
                || lang.equals(original) || "en".equals(original)) return own;
        try {
            String english = get("/" + p.kind + "/" + p.id + "?language=en-US").optString(field);
            return english.isEmpty() ? own : english;
        } catch (Exception e) {
            return own;
        }
    }

    /** TV genres that TMDB returns in English even in other languages (pt-BR, es, de…). */
    private static String genre(String name) {
        switch (name) {
            case "Action & Adventure": return Ui.tr("genre|Action & Adventure");
            case "Sci-Fi & Fantasy": return Ui.tr("genre|Sci-Fi & Fantasy");
            case "War & Politics": return Ui.tr("genre|War & Politics");
            case "Kids": return Ui.tr("genre|Kids");
            case "News": return Ui.tr("genre|News");
            case "Soap": return Ui.tr("genre|Soap");
            case "Talk": return Ui.tr("genre|Talk");
            default: return name;
        }
    }

    /**
     * The trailer's YouTube key: an official Trailer first, then any Trailer, then a Teaser, then a Featurette (an
     * announced film's "glimpse" is filed so: KHxRK: Reunion); null without one.
     */
    static String trailer(JSONObject videos) {
        JSONArray list = videos == null ? null : videos.optJSONArray("results");
        String best = null;
        int bestRank = 0;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject v = list.optJSONObject(i);
            if (v == null || !"YouTube".equals(v.optString("site")) || v.optString("key").isEmpty()) continue;
            String type = v.optString("type");
            int rank = type.equals("Trailer") ? (v.optBoolean("official") ? 4 : 3) : type.equals("Teaser") ? 2 : type.equals("Featurette") ? 1 : 0;
            if (rank > bestRank) {
                bestRank = rank;
                best = v.optString("key");
            }
        }
        return best;
    }

    /**
     * A non-English title's key art: the most voted backdrop with the title written on it, in the film's language or
     * English, 1280 wide or more (TMDB's order on a tie). Their pictures without text are mostly stills from the film
     * (Tamil above all), and the ones with the title are the poster's artwork. Null: English, or none.
     */
    static String keyArt(JSONObject images, String lang) {
        JSONArray list = images == null ? null : images.optJSONArray("backdrops");
        if (lang == null || lang.isEmpty() || lang.equals("en")) return null;
        String best = null;
        int bestVotes = -1;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject b = list.optJSONObject(i);
            String on = b == null ? "" : b.optString("iso_639_1", ""), path = b == null ? "" : b.optString("file_path", "");
            if (path.isEmpty() || b.isNull("iso_639_1") || !(on.equals(lang) || on.equals("en")) || b.optInt("width") < 1280) continue;
            int votes = b.optInt("vote_count") * 2 + (b.optInt("width") >= 1920 ? 1 : 0);   // equally voted: the sharper one
            if (votes > bestVotes) {
                best = path;
                bestVotes = votes;
            }
        }
        return best;
    }

    /**
     * A non-English title's logo (a transparent picture of its name), for the wide card of one without key art:
     * English first, then its own language, then untagged; the most voted of those. Null: English, or none.
     */
    static String logo(JSONObject images, String lang) {
        JSONArray list = images == null ? null : images.optJSONArray("logos");
        if (lang == null || lang.isEmpty() || lang.equals("en")) return null;
        String best = null;
        int bestRank = -1;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject b = list.optJSONObject(i);
            String path = b == null ? "" : b.optString("file_path", "");
            if (path.isEmpty()) continue;
            String on = b.isNull("iso_639_1") ? "" : b.optString("iso_639_1", "");
            if (!(on.isEmpty() || on.equals("en") || on.equals(lang))) continue;
            int rank = (on.equals("en") ? 2000 : on.equals(lang) ? 1000 : 0) + Math.min(999, b.optInt("vote_count"));
            if (rank > bestRank) {
                best = path.replace(".svg", ".png");   // TMDB's image server draws an SVG as a PNG when asked so
                bestRank = rank;
            }
        }
        return best;
    }

    /**
     * The title's backdrop: TMDB's own choice (`backdrop_path`, the one its members voted up, usually the key art) when
     * no text is written over it, unless another picture is clearly the favourite (10 votes or more, twice the default's:
     * most titles have a few votes per picture, where "most voted" is a coin flip). When the default has text over it:
     * the most voted one without text (our own text goes on top of it). At least 1280 wide when there is one. Null:
     * nothing without text, keep TMDB's choice. The width never outranks the votes beyond that 1280: "closest to 1920"
     * swapped a 4K key art with 6 votes for an unvoted 1920 frame (Retro, and most Tamil titles).
     */
    private static String bestBackdrop(JSONObject images, String primary) {
        JSONArray list = images == null ? null : images.optJSONArray("backdrops");
        String best = null;
        boolean bestWide = false, primaryWide = false, primaryFound = false;
        int bestVotes = -1, primaryVotes = 0;
        double bestRating = -1;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject b = list.optJSONObject(i);
            String path = b == null ? "" : b.optString("file_path", "");
            if (path.isEmpty() || !b.isNull("iso_639_1")) continue;   // no text written on it
            boolean wide = b.optInt("width") >= 1280;
            int votes = b.optInt("vote_count");
            double rating = b.optDouble("vote_average", 0);
            if (path.equals(primary)) {
                primaryFound = true;
                primaryWide = wide;
                primaryVotes = votes;
            }
            // Wide enough first, then the most voted, then the best rated.
            if (best == null || (wide ? 1 : 0) > (bestWide ? 1 : 0) || (wide == bestWide && (votes > bestVotes || (votes == bestVotes && rating > bestRating)))) {
                best = path;
                bestWide = wide;
                bestVotes = votes;
                bestRating = rating;
            }
        }
        if (!primaryFound) return best;   // TMDB's default has text on it (or isn't listed): the favourite of the rest
        // The default stays unless another picture is clearly the favourite: 10 votes or more, and twice the default's.
        // (Most titles have a handful of votes per picture: there "most voted" is a coin flip, and the default is as good.)
        if (best != null && !best.equals(primary) && bestWide && (!primaryWide || (bestVotes >= 10 && bestVotes >= 2 * primaryVotes))) return best;
        return primary;
    }

    /** The SERVICES row for a TMDB name: the installed one first, when a service has more than one package. */
    private String[] service(String name, int providerId) {
        String n = name.toLowerCase(Locale.ROOT);
        String[] first = null;
        // "HBO Max Amazon Channel", "Apple TV Amazon Channel"...: a subscription sold inside another app, not this one.
        if (n.contains(" channel")) return null;
        for (String[] s : SERVICES) {
            // Apple TV: only the streaming service (TMDB provider 350); provider 2 is the Apple TV Store (rent or buy).
            if (s[1].equals("appletv") && providerId != 350) continue;
            if (!(s[0].equals("max") ? n.matches(".*\\bmax\\b.*") : n.contains(s[0]))) continue;
            if (installed(s[2])) return s;
            if (first == null) first = s;
        }
        return first;
    }

    /** Services named in hide_services (config.properties), trimmed and lowercased: never a source of picks. */
    private static final Set<String> HIDDEN = new HashSet<>();
    static {
        for (String s : Config.HIDE_SERVICES.split(",")) {
            String key = s.trim().toLowerCase(Locale.ROOT);
            if (!key.isEmpty()) HIDDEN.add(key);
        }
    }

    /** The service's app is on the TV, and the service isn't hidden (an app the TV ships without a subscription, say). */
    /** Whether the app is on the TV, asked of the package manager at most every 30 s (now() asks for every tab on each tick). */
    private boolean installed(String pkg) {
        if (!HIDDEN.isEmpty()) for (String[] s : SERVICES) if (s[2].equals(pkg) && HIDDEN.contains(s[1])) return false;
        long now = android.os.SystemClock.uptimeMillis();
        long[] known = installedCache.get(pkg);
        if (known != null && now - known[0] < 30_000) return known[1] != 0;
        boolean on = HomeApps.launchIntent(context.getPackageManager(), pkg) != null;
        installedCache.put(pkg, new long[] {now, on ? 1 : 0});
        return on;
    }
    private final Map<String, long[]> installedCache = new ConcurrentHashMap<>();   // package → {when asked, 1 = installed}

    private long sourceStamp() {
        long stamp = (Keys.tmdb().hashCode() * 31L + Prefs.region().hashCode()) * 31L + (Config.HIDE_ANIMATION ? 1 : 0);
        List<String> languages = Prefs.contentLanguages();
        if (languages != null) stamp = stamp * 31L + new HashSet<>(languages).hashCode();   // their order doesn't matter
        for (String[] service : SERVICES) stamp = stamp * 31L + (installed(service[2]) ? service[2].hashCode() : 0);
        return stamp;
    }

    // MARK: - Links (the title's own page in its app): JustWatch first (TMDB's own "where to watch" source, which also
    // gives each offer's Android TV intent: hotstar://content/…, sunnxt://deeplink/…, Netflix with source=30), then
    // Watchmode with your key (its web addresses, which most apps take). Looked up once per title and saved.

    private static String linkKey(Pick p, String app) {
        return "lk:" + p.kind + p.id + app;   // lk: since JustWatch (wm, wm2: Watchmode alone)
    }

    /** JustWatch's ratings of a title, saved with its links ("" when JustWatch doesn't know it). */
    private static String scoreKey(Pick p) {
        return "sc:" + p.kind + p.id;
    }

    /** The title's services on the TV: the first one, then the alternatives. */
    private static List<String> servicesOf(Pick p) {
        List<String> out = new ArrayList<>();
        out.add(p.app);
        for (String[] a : p.alts) out.add(a[0]);
        return out;
    }

    private boolean needsLink(Pick p) {
        if (System.currentTimeMillis() < linkRetryAt) return false;
        if (p.pkg == null) return out(p) && System.currentTimeMillis() - cache.getLong("jwn:" + p.kind + p.id, 0) >= 24 * 3_600_000L;
        if (cache.getString(scoreKey(p), null) == null || ratingsOld(p)) return true;
        for (String app : servicesOf(p)) if (cache.getString(linkKey(p, app), null) == null) return true;
        return false;
    }

    /**
     * Ratings saved before IMDb had any, or of a title out in the last 90 days (its votes still move): asked again, once a
     * day. They were kept as first saved (Ramayana: Rise of a Legend, saved at its release, showed only TMDB's).
     */
    private boolean ratingsOld(Pick p) {
        long now = System.currentTimeMillis();
        return (p.imdb == 0 || now - p.releasedAt < 90 * 24 * 3_600_000L)
                && now - cache.getLong("jwn:" + p.kind + p.id, 0) >= 24 * 3_600_000L;
    }

    /** Puts the saved ratings on the pick ("sc:" entry: "imdb,votes,tomato,fresh,jw"). True if there was an entry. */
    private boolean loadScores(Pick p) {
        String saved = cache.getString(scoreKey(p), null);
        if (saved == null) return false;
        String[] f = saved.split(",");
        if (f.length == 5) {
            try {
                p.setRatings(Double.parseDouble(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]), f[3].equals("1"), Integer.parseInt(f[4]));
            } catch (NumberFormatException ignored) {
            }
        }
        return true;
    }

    private static String scoresText(Pick p) {
        return p.imdb + "," + p.imdbVotes + "," + p.tomato + "," + (p.certifiedFresh ? "1" : "0") + "," + p.jw;
    }

    /** Watchmode: a key is set and it hasn't refused it (a refused key isn't tried again until it changes). */
    private boolean watchmodeOn() {
        String key = Keys.watchmode();
        return !key.isEmpty() && cache.getInt("wm:refused", 0) != key.hashCode();
    }

    private static void setLink(Pick p, String app, String link) {
        if (app.equals(p.app)) p.link = link.isEmpty() ? null : link;
        else p.altLinks.put(app, link);
    }

    /** Sets the links of the title's services from what was looked up before, or looks them up (JustWatch, then Watchmode). */
    private void findLink(Pick p) {
        if (p.pkg == null) {
            loadScores(p);
            if (out(p)) findFromJustWatch(p);
            return;
        }
        List<String> apps = servicesOf(p);
        boolean missing = !loadScores(p) || ratingsOld(p);
        for (String app : apps) {
            String saved = cache.getString(linkKey(p, app), null);
            if (saved != null) setLink(p, app, saved); else missing = true;
        }
        if (!missing || System.currentTimeMillis() < linkRetryAt) return;
        Map<String, String> links;
        String from = "JustWatch";
        try {
            links = justwatchLinks(p, apps);
        } catch (Exception e) {
            linkRetryAt = System.currentTimeMillis() + 10 * 60_000L;   // network, or the API changed: not again right away
            AppLog.w("justwatch: " + e.getMessage());
            return;
        }
        if (!links.containsKey(p.app) && watchmodeOn()) {
            try {
                for (Map.Entry<String, String> entry : watchmodeLinks(p, apps).entrySet()) {
                    if (!links.containsKey(entry.getKey())) {
                        links.put(entry.getKey(), entry.getValue());
                        from = "Watchmode";
                    }
                }
            } catch (Exception e) {
                if ("Watchmode returned HTTP 401".equals(e.getMessage())) {
                    cache.edit().putInt("wm:refused", Keys.watchmode().hashCode()).apply();
                }
                linkRetryAt = System.currentTimeMillis() + 10 * 60_000L;   // quota or network: not again right away
                AppLog.w("watchmode: " + e.getMessage());
                return;
            }
        }
        SharedPreferences.Editor e = cache.edit().putString(scoreKey(p), scoresText(p)).putLong("jwn:" + p.kind + p.id, System.currentTimeMillis());
        StringBuilder log = new StringBuilder("link “" + p.title + "” (IMDb " + p.imdbText + ", RT " + p.tomatoText + "):");
        for (String app : apps) {
            String link = links.containsKey(app) ? links.get(app) : cache.getString(linkKey(p, app), "");   // asked again for the ratings: a link found before stays
            e.putString(linkKey(p, app), link);
            setLink(p, app, link);
            log.append(' ').append(SERVICE_NAME.get(app)).append(' ').append(link.isEmpty() ? "none" : describe(link) + " (" + from + ")");
        }
        e.apply();
        AppLog.w(log.toString());
    }

    /**
     * A new title TMDB has no streaming data for yet (Indian releases, mostly): JustWatch's flat-rate and free offers on the
     * TV's installed apps give it a service and a link. A "no" is remembered for a day.
     */
    /** Out already, and TMDB lists no service for it in the region (not even one the TV lacks, or a rental): JustWatch may know one. */
    private static boolean noService(Pick p) {
        return out(p) && p.app == null && p.elsewhere == null && p.rentOn == null && p.inCinemas <= System.currentTimeMillis();
    }

    /** Out already, in cinemas or on a service the TV lacks too: JustWatch may have its ratings (Ramayana: Rise of a Legend had only TMDB's). */
    private static boolean out(Pick p) {
        return p.id > 0 && p.detailed && p.releasedAt > 0 && p.releasedAt <= System.currentTimeMillis();
    }

    private void findFromJustWatch(Pick p) {
        String none = "jwn:" + p.kind + p.id;
        if (System.currentTimeMillis() < linkRetryAt || System.currentTimeMillis() - cache.getLong(none, 0) < 24 * 3_600_000L) return;
        List<String> apps = new ArrayList<>();   // none: only the ratings are wanted
        if (noService(p)) for (String[] s : SERVICES) if (installed(s[2]) && !apps.contains(s[1])) apps.add(s[1]);
        String ratings = scoresText(p);
        Map<String, String> links;
        try {
            links = justwatchLinks(p, apps);
        } catch (Exception e) {
            linkRetryAt = System.currentTimeMillis() + 10 * 60_000L;
            AppLog.w("justwatch: " + e.getMessage());
            return;
        }
        List<String> found = new ArrayList<>();
        for (String app : apps) if (links.containsKey(app)) found.add(app);
        if (found.isEmpty()) {
            cache.edit().putLong(none, System.currentTimeMillis()).putString(scoreKey(p), scoresText(p)).apply();
            if (!ratings.equals(scoresText(p))) notifyListeners();
            return;
        }
        p.alts.clear();
        p.altLinks.clear();
        for (String app : found) {
            String pkg = null;
            for (String[] s : SERVICES) if (s[1].equals(app) && installed(s[2])) { pkg = s[2]; break; }
            if (p.app == null) {
                p.app = app;
                p.pkg = pkg;
            } else {
                p.alts.add(new String[] {app, pkg});
            }
        }
        SharedPreferences.Editor e = cache.edit().putString(scoreKey(p), scoresText(p));
        StringBuilder log = new StringBuilder("link “" + p.title + "” (TMDB lists no service):");
        for (String app : found) {
            e.putString(linkKey(p, app), links.get(app));
            setLink(p, app, links.get(app));
            log.append(' ').append(SERVICE_NAME.get(app)).append(' ').append(describe(links.get(app))).append(" (JustWatch)");
        }
        e.apply();
        p.meta = p.meta.isEmpty() ? SERVICE_NAME.get(p.app) : p.meta + " · " + SERVICE_NAME.get(p.app);
        AppLog.w(log.toString());
        notifyListeners();
    }

    /** For the log: the scheme of an Android intent ("hotstar://"), or the host of a web address. */
    private static String describe(String link) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(";scheme=([a-z0-9.+-]+)").matcher(link);
        if (link.startsWith("intent:") && m.find()) return m.group(1) + "://";
        return link.replaceAll("^https?://([^/]+).*$", "$1");
    }

    /** Which of the title's services an offer's or source's name is ("Amazon Prime Video" → "prime"), or null. */
    private static String serviceOf(String name, List<String> apps) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.contains(" channel")) return null;   // a subscription sold inside another app
        n = n.replace(" ", "");
        for (String[] s : SERVICES) {
            if (!apps.contains(s[1])) continue;
            String want = s[0].replace(" ", "");
            if (want.equals("max") ? n.equals("max") : n.contains(want)) return s[1];
        }
        return null;
    }

    private static final String JUSTWATCH = "https://apis.justwatch.com/graphql";
    private static final String JW_QUERY = "query Search($country: Country!, $language: Language!, $q: String!) {"
            + " popularTitles(country: $country, first: 8, filter: {searchQuery: $q}) { edges { node { ... on MovieOrShow {"
            + " objectType content(country: $country, language: $language) { title originalReleaseYear externalIds { tmdbId }"
            + " scoring { imdbScore imdbVotes tomatoMeter certifiedFresh jwRating } }"
            + " offers(country: $country, platform: WEB) { monetizationType standardWebURL deeplinkURL(platform: ANDROID_TV)"
            + " package { clearName } } } } } } }";

    /**
     * JustWatch: the title found by name and matched by TMDB id (or by name and year); its offers on the title's services
     * (subscription, ads or free): the Android TV intent when there is one, else the web address. Service → link.
     */
    private Map<String, String> justwatchLinks(Pick p, List<String> apps) throws IOException, org.json.JSONException {
        Map<String, String> out = new HashMap<>();
        JSONObject body = new JSONObject().put("query", JW_QUERY)
                .put("variables", new JSONObject().put("country", Prefs.region()).put("language", "en").put("q", p.title));
        JSONObject res = post(JUSTWATCH, body.toString());
        if (res.has("errors")) throw new IOException("JustWatch: " + res.getJSONArray("errors").optJSONObject(0).optString("message"));
        JSONObject data = res.optJSONObject("data");
        JSONObject titles = data == null ? null : data.optJSONObject("popularTitles");
        JSONArray edges = titles == null ? null : titles.optJSONArray("edges");
        String wantKind = p.kind.equals("movie") ? "MOVIE" : "SHOW";
        Calendar cal = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        cal.setTimeInMillis(p.releasedAt);
        int year = p.releasedAt == 0 ? 0 : cal.get(Calendar.YEAR);
        JSONObject match = null, byName = null;
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject node = edges.getJSONObject(i).optJSONObject("node");
            if (node == null || !wantKind.equals(node.optString("objectType"))) continue;
            JSONObject content = node.optJSONObject("content");
            JSONObject ids = content == null ? null : content.optJSONObject("externalIds");
            if (ids != null && String.valueOf(ids.opt("tmdbId")).equals(String.valueOf(p.id))) {
                match = node;
                break;
            }
            if (byName == null && content != null && content.optString("title").equalsIgnoreCase(p.title)
                    && (year == 0 || Math.abs(content.optInt("originalReleaseYear") - year) <= 1)) byName = node;
        }
        if (match == null) match = byName;
        if (match == null) {
            AppLog.w("justwatch: no match for “" + p.title + "” among " + (edges == null ? 0 : edges.length()));
            return out;
        }
        JSONObject content = match.optJSONObject("content");
        JSONObject sc = content == null ? null : content.optJSONObject("scoring");
        if (sc != null) {
            p.setRatings(sc.optDouble("imdbScore", 0), sc.optInt("imdbVotes", 0), sc.optInt("tomatoMeter", 0),
                    sc.optBoolean("certifiedFresh", false), (int) Math.round(sc.optDouble("jwRating", 0) * 100));
        }
        JSONArray offers = match.optJSONArray("offers");
        for (int j = 0; offers != null && j < offers.length(); j++) {
            JSONObject o = offers.getJSONObject(j);
            String type = o.optString("monetizationType");
            if (!type.equals("FLATRATE") && !type.equals("ADS") && !type.equals("FREE")) continue;
            JSONObject pack = o.optJSONObject("package");
            String app = serviceOf(pack == null ? "" : pack.optString("clearName"), apps);
            if (app == null) continue;
            String intent = o.optString("deeplinkURL"), url = o.optString("standardWebURL"), have = out.get(app);
            if (intent.startsWith("intent:")) out.put(app, intent);   // the intent beats a web address
            else if ((have == null || have.isEmpty()) && url.startsWith("https://")) out.put(app, url);
        }
        return out;
    }

    private static JSONObject post(String url, String json) throws IOException, org.json.JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "FreeMyTV/1.0 (Android TV)");
        try {
            c.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("JustWatch returned HTTP " + code);
            return new JSONObject(read(c.getInputStream()));
        } finally {
            c.disconnect();
        }
    }

    /** Watchmode (2 requests of the free plan's 2,500 a month): the title's page on each of its services. */
    private Map<String, String> watchmodeLinks(Pick p, List<String> apps) throws Exception {
        Map<String, String> out = new HashMap<>();
        JSONArray found = new JSONObject(watchmode("/search/?search_field=tmdb_" + p.kind + "_id&search_value=" + p.id))
                .optJSONArray("title_results");
        if (found == null || found.length() == 0) return out;
        JSONArray sources = new JSONArray(watchmode("/title/" + found.getJSONObject(0).getInt("id") + "/sources/?regions=" + Prefs.region()));
        for (int i = 0; i < sources.length(); i++) {
            JSONObject src = sources.getJSONObject(i);
            String app = serviceOf(src.optString("name"), apps);
            // "sub" is the subscription; "free" is the ad-supported tier of the same app (JioHotstar lists many titles so).
            String type = src.optString("type");
            if (app != null && !out.containsKey(app) && (type.equals("sub") || type.equals("free"))
                    && src.optString("web_url").startsWith("https://")) out.put(app, src.optString("web_url"));
        }
        return out;
    }

    private static String watchmode(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.watchmode.com/v1" + path + (path.contains("?") ? "&" : "?")
                + "apiKey=" + URLEncoder.encode(Keys.watchmode(), "UTF-8")).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Watchmode returned HTTP " + code);
            return read(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    /** Work for the other parts of the app that waits on TMDB: one of the details' threads. */
    void background(Runnable work) {
        detailIo.execute(work);
    }

    /** A TMDB call for the other parts of the app (Continue Watching looks a title up by name). */
    JSONObject api(String path) throws IOException, org.json.JSONException {
        return get(path);
    }

    static final class HttpError extends IOException {
        final int code;

        HttpError(int code) {
            super(code == 401 ? "TMDB rejected the key" : "TMDB returned HTTP " + code);
            this.code = code;
        }
    }

    private JSONObject get(String path) throws IOException, org.json.JSONException {
        return Kids.on() ? Kids.get(this, path) : ask(path);
    }

    /** As TMDB answers it, whoever is at the TV: only for get() and Kids. */
    JSONObject ask(String path) throws IOException, org.json.JSONException {
        // Some evenings a third to a half of this home line's TMDB connections are reset (at once, not after a wait): five tries.
        for (int tries = 1; ; tries++) {
            try {
                return getOnce(path);
            } catch (java.net.SocketException | javax.net.ssl.SSLException e) {
                if (tries == 5) throw e;
            }
        }
    }

    private JSONObject getOnce(String path) throws IOException, org.json.JSONException {
        String key = readKey();
        if (key == null) throw new IOException("no TMDB key");
        boolean bearer = key.startsWith("eyJ");   // read access token (v4) or API key (v3)
        String url = API + path + (bearer ? "" : (path.contains("?") ? "&" : "?") + "api_key=" + URLEncoder.encode(key, "UTF-8"));
        HttpURLConnection c = searchRequest((HttpURLConnection) new URL(url).openConnection());
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Accept", "application/json");
        if (bearer) c.setRequestProperty("Authorization", "Bearer " + key);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new HttpError(code);
            return new JSONObject(read(c.getInputStream()));
        } finally {
            searchRequests.remove(c);
            c.disconnect();
        }
    }

    private String readKey() {
        String key = Keys.tmdb();
        return key.isEmpty() ? null : key;
    }

    // MARK: - Images (TMDB originals on disk, enough for every tab's whole list; this hour's kept ready in memory)

    /** Every tab's 24 and some room: about 200 KB each at w1280 (a 1080p TV), so the screensaver's rounds don't download again. */
    private static int imagesOnDisk() { return Math.max(7, Tabs.enabled().size()) * LIST_SIZE + ROW_MAX + 8; }

    /** Synchronized: the fetch job (io) and an image build (imageIo) may want the same file; the second finds it there. */
    private void download(Pick p) throws IOException {
        download(IMAGES, Backdrop.W, p.backdrop, imageFile(p));
    }

    /** The narrow card's poster or the wide card's logo (w500: the card is 336 across), in a folder of its own: the screensaver reads the other. */
    private Bitmap small(Pick p, String path) {
        if (path == null) return null;
        File f = new File(new File(context.getCacheDir(), "recs-posters"), path.replace("/", ""));
        try {
            download("w500", 500, path, f);
            Bitmap b = BitmapFactory.decodeFile(f.getPath());
            //noinspection ResultOfMethodCallIgnored
            if (b == null) f.delete();   // unreadable: fetched again next time
            return b;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if (!Jellyfin.isImage(path)) AppLog.w("poster or logo \u201c" + p.title + "\u201d: " + e.getMessage());
            return null;   // the card is cut from the backdrop, as before
        }
    }

    /** TMDB's picture in its `size`, or Jellyfin's `width` wide. */
    private synchronized void download(String size, int width, String path, File f) throws IOException {
        if (f.exists()) return;
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        if (Jellyfin.isImage(path)) {
            Jellyfin.image(Keys.jellyfinUrl(), Keys.jellyfin(), path, width, f);
            prune(f.getParentFile());
            return;
        }
        File part = new File(f.getPath() + ".part");
        HttpURLConnection c = (HttpURLConnection) new URL("https://image.tmdb.org/t/p/" + size + path).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
            if (c.getResponseCode() != 200) throw new IOException("image HTTP " + c.getResponseCode());   // an error page isn't a picture
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(f)) throw new IOException("couldn't save the image");
        prune(f.getParentFile());
    }

    /** Reads the photo (≥ the UI's width) and builds the backdrop (Backdrop: cards plus frosted and glass versions). */
    private void loadImage(Pick p) {
        synchronized (images) {
            if (images.containsKey(p.backdrop)) return;
        }
        File f = imageFile(p);
        try {
            download(p);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= Backdrop.W) opts.inSampleSize *= 2;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), opts);
            if (b == null) throw new IOException("unreadable image");
            long started = System.nanoTime();
            boolean forLight = light;
            Backdrop backdrop = Backdrop.make(b, forLight, false, forLight ? small(p, p.poster) : null, p.art, forLight && !p.art ? small(p, p.logo) : null);
            if (forLight != light) return;   // the design changed midway: this one is stale
            AppLog.w("backdrop \u201c" + p.title + "\u201d: " + bounds.outWidth + "×" + bounds.outHeight + " → " + Backdrop.W + "×" + Backdrop.H
                    + " in " + (System.nanoTime() - started) / 1_000_000 + " ms" + (backdrop.wide != null && backdrop.wide.getConfig() == Bitmap.Config.HARDWARE ? ", cards on the GPU" : ""));
            synchronized (images) {
                images.put(p.backdrop, backdrop);
                // Every tab's cards of this hour stay ready (switching tabs or coming back home draws them at once);
                // the full-photo design holds this tab's and the last tab's.
                int keep = forLight ? Math.max(12, Tabs.enabled().size() * CARDS) : 6;
                while (images.size() > keep) retire(images.remove(images.keySet().iterator().next()));
            }
            notifyListeners();
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            imageFailed(p.backdrop);
            if (Jellyfin.isImage(p.backdrop)) {
                notifyListeners();   // the plain card, not one that seems to load for as long as the computer is off
                return;
            }
            AppLog.w("recommendation image: " + e.getMessage());
        }
    }

    /** What a Jellyfin item without a picture shows, or one whose picture can't be had now: made once, never released. */
    private volatile Backdrop plain;

    private void imageFailed(String path) {
        if (Jellyfin.isImage(path) && plain == null) {
            try {
                plain = plainBackdrop();
            } catch (OutOfMemoryError e) {
                AppLog.w("plain card: no memory");
            }
        }
        failed.put("i:" + path, System.currentTimeMillis());
    }

    private static Backdrop plainBackdrop() {
        Bitmap b = Bitmap.createBitmap(Backdrop.W, Backdrop.H, Bitmap.Config.ARGB_8888);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.DITHER_FLAG);
        paint.setShader(new android.graphics.LinearGradient(0, 0, Backdrop.W, Backdrop.H, 0xFF3A3A46, 0xFF1E1E26, android.graphics.Shader.TileMode.CLAMP));
        new android.graphics.Canvas(b).drawPaint(paint);
        return Backdrop.make(b, true);
    }

    /** A Jellyfin picture that didn't come waits longer (its computer is off for hours); fetchLibrary asks again as soon as it answers. */
    private static long imageWait(String path) {
        return Jellyfin.isImage(path) ? 10 * 60_000L : IMAGE_WAIT;
    }

    void trim() {
        // The tab on screen keeps its cards (the first tab's when none was told), so they are not gray when you come back.
        java.util.Set<String> keep = new java.util.HashSet<>();
        Tabs.Tab tab = current;
        for (Pick p : tab == null ? now() : now(tab)) if (p.backdrop != null) keep.add(p.backdrop);
        synchronized (images) {
            for (java.util.Iterator<Map.Entry<String, Backdrop>> it = images.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Backdrop> e = it.next();
                if (keep.contains(e.getKey())) continue;
                retire(e.getValue());
                it.remove();
            }
        }
    }

    private static void prune(File dir) {
        // A download cut off when the system stopped the app leaves its .part behind.
        long stale = System.currentTimeMillis() - 10 * 60_000L;
        File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
        for (int i = 0; parts != null && i < parts.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            if (parts[i].lastModified() < stale) parts[i].delete();
        }
        File[] files = dir.listFiles((d, name) -> !name.endsWith(".part"));
        if (files == null || files.length <= imagesOnDisk()) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < files.length - imagesOnDisk(); i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    // MARK: - Search (the Search page): TMDB's multi search, then each result's details and links, as the picks get them

    /** A small picture (a poster, 2:3, for Search and the Info page's rows; else 16:9, the All Apps card's size) and its shader for the rounded corners. */
    static final class Thumb {
        final Bitmap bitmap;
        final android.graphics.BitmapShader shader;

        Thumb(Bitmap b) {
            bitmap = b;
            shader = new android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
        }
    }

    private static final int SEARCH_MAX = 15, THUMBS = 40;   // a series' page shows 6 episodes and two rows of posters at once
    private static final int SEARCH_STEP = 18;   // the Search page shows three rows of six, and three more each time its last row is reached
    /** Their own threads: a search mustn't wait behind five tabs' details, and the pictures load alongside the details. */
    private final ExecutorService searchIo = Ui.background(1), searchFill = Ui.background(1), thumbIo = Ui.background(1), searchPages = Ui.background(8);
    private final int SEARCH_PAGES = Kids.on() ? 2 : 8;   // in a kids' profile each title of them is asked its rating
    private final List<Pick> results = new ArrayList<>();   // guarded by itself
    private final Map<String, Thumb> thumbs = new LinkedHashMap<String, Thumb>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Thumb> eldest) { return size() > THUMBS; }
    };
    private final Set<String> thumbPending = new HashSet<>();   // guarded by thumbs
    private static volatile int searchSeq;
    /** The search a thread is working for (none: the rest of the app), and that search's open requests: the next search closes them. */
    private static final ThreadLocal<Integer> searchOf = new ThreadLocal<>();
    private static final Set<HttpURLConnection> searchRequests = Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<HttpURLConnection, Boolean>());
    private final ExecutorService searchCancel = Ui.background(1);   // closing a socket is network work: not on the UI thread
    private volatile int thumbGen;   // a poster still waiting its turn when the results change is not downloaded

    /** A request of a search's thread: refused once another search began, and closed by it while it waits for the answer. */
    private static HttpURLConnection searchRequest(HttpURLConnection c) throws IOException {
        Integer of = searchOf.get();
        if (of == null) return c;
        searchRequests.add(c);
        if (of != searchSeq) {   // after the add: the search that began meanwhile may have closed the others already
            searchRequests.remove(c);
            throw new IOException("search cancelled");
        }
        return c;
    }

    /** `work` as the search `seq`'s: not started once another began. */
    private static <T> java.util.concurrent.Callable<T> forSearch(final int seq, final java.util.concurrent.Callable<T> work) {
        return () -> {
            searchOf.set(seq);
            try {
                if (seq != searchSeq) throw new IOException("search cancelled");
                return work.call();
            } finally {
                searchOf.remove();
            }
        };
    }

    /** The search before this one: its waiting requests are closed, and what it had not started doesn't start. */
    private void cancelSearch() {
        synchronized (searchQuiet) { searchQuiet.notifyAll(); }
        searchCancel.execute(() -> {
            for (HttpURLConnection c : searchRequests) {
                if (searchRequests.remove(c)) c.disconnect();
            }
        });
    }

    /** The Search page closed: nothing more is asked for it. */
    void stopSearch() {
        ++searchSeq;
        searching = false;
        cancelSearch();
    }
    private volatile boolean searching;
    private volatile String searchQuery = "", searchError = "", resultsQuery = "", searchMeant = "";
    private volatile boolean searchWide;
    private static final int KNOWN_VOTES = 30, TYPING_PAUSE_MS = 1200;
    private final Object searchQuiet = new Object();
    private final Map<String, JSONObject> searchAnswers = new LinkedHashMap<String, JSONObject>(32, 0.75f, true) {   // guarded by itself
        @Override protected boolean removeEldestEntry(Map.Entry<String, JSONObject> eldest) { return size() > 60; }
    };
    private final Map<String, Pick> searchDetailed = Collections.synchronizedMap(new LinkedHashMap<String, Pick>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Pick> eldest) { return size() > 60; }
    });
    /** The Search page's filters: "movie", "tv" or "" (both); a TMDB language code or "" (all). Kept while the app runs. */
    volatile String searchKind = "movie", searchLang = "", searchGenres = "";   // genres: several, comma separated (Genres.ALL)
    /** Everything the search found, the best first: the page shows the first rows of it (searchMore adds rows). */
    private volatile List<Pick> searchRanked = new ArrayList<>();
    /** What searchMore asks TMDB's next pages with once `searchRanked` is all shown: {words, kind, language, genres}; null: nothing (no words, or still searching). */
    private volatile String[] moreOf;
    private volatile int morePage, moreTotal;
    private volatile boolean moreDry;   // TMDB has no more of these words
    private final java.util.concurrent.atomic.AtomicBoolean moreBusy = new java.util.concurrent.atomic.AtomicBoolean();

    /** The download picker's choices ("res", "site", "lang", "cam", "sort"), kept from one film to the next. */
    String downloadFilter(String key) {
        return cache.getString("dl:" + key, "");
    }

    void setDownloadFilter(String key, String value) {
        cache.edit().putString("dl:" + key, value).apply();
    }

    /** Movies (what the page starts with), Series or both: kept across restarts. */
    void setSearchKind(String kind) {
        searchKind = kind;
        cache.edit().putString("searchKind", kind).apply();
    }

    /**
     * The Search page's last row has the focus: three more rows of what was found (TMDB's first 8 pages, ranked here);
     * then TMDB's next pages, in its order after those. The listeners hear. Nothing while a search runs.
     */
    void searchMore() {
        final int seq = searchSeq;
        if (searching || moreDry || !moreBusy.compareAndSet(false, true)) return;
        searchIo.execute(() -> {
            searchOf.set(seq);
            try {
                final List<Pick> ranked = new ArrayList<>(searchRanked), list, rest = new ArrayList<>();
                final String[] of = moreOf;
                synchronized (results) { list = new ArrayList<>(results); }   // the ones on the page, with their details
                Set<String> keys = new HashSet<>();
                for (Pick p : list) keys.add(key(p));
                for (Pick p : ranked) if (!keys.contains(key(p))) rest.add(p);
                for (Pick p : ranked) keys.add(key(p));
                if (of != null && !Kids.on()) {   // a kids' profile asks each title's rating: what it has is all
                    Set<String> yours = new HashSet<>(Tabs.languages());
                    String[] kinds = of[1].isEmpty() ? new String[] {"movie", "tv"} : new String[] {of[1]};
                    // A page can hold nothing the filters let through (Tamil: a title in a hundred): a few of them at a time.
                    for (int tries = 0; tries < 6 && rest.size() < SEARCH_STEP && morePage < Math.min(moreTotal, 500) && seq == searchSeq; tries++) {
                        List<Future<JSONObject>> pages = new ArrayList<>();
                        for (String kind : kinds) pages.add(askPage(of[0], kind, morePage + 1, seq));
                        Map<String, Pick> found = new LinkedHashMap<>();
                        for (int n = 0; n < kinds.length; n++) take(pages.get(n).get().getJSONArray("results"), kinds[n], of[0], null, of[1], of[2], of[3], yours, found);
                        morePage++;
                        for (Pick p : found.values()) {
                            if (!keys.add(key(p))) continue;
                            rest.add(p);
                            ranked.add(p);
                        }
                    }
                }
                if (seq != searchSeq) return;
                if (rest.isEmpty()) {
                    moreDry = true;
                    return;
                }
                final List<Pick> added = new ArrayList<>(rest.subList(0, Math.min(rest.size(), SEARCH_STEP)));
                keepDetails(added);   // one an earlier search asked about already
                list.addAll(added);
                searchRanked = ranked;
                publish(list, resultsQuery);
                AppLog.w("search: " + added.size() + " more results, " + list.size() + " of " + ranked.size() + " shown");
                if (of == null) return;   // the popular titles: known in full already
                final long began = System.currentTimeMillis();
                searchFill.execute(() -> {
                    searchOf.set(seq);
                    try {
                        fill(added, of[0], seq, false, ranked.size(), began);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        searchOf.remove();
                    }
                });
            } catch (Exception e) {
                if (seq == searchSeq) AppLog.w("more search results: " + e.getMessage());
            } finally {
                searchOf.remove();
                moreBusy.set(false);
            }
        });
    }

    /**
     * Looks the name up (movies and series, in the TV's language), shows what TMDB found at once, then fills in each
     * result's details (the app it is on, genre, runtime, score, trailer) and link. The order is Titles.searchRank's:
     * the name you are typing, then the well known and the new. Listeners hear about each step. A new search cancels
     * the previous one's remaining steps.
     */
    void search(String query) {
        search(query, false);
    }

    /** `typing`: the words may not be whole yet, so what costs requests per result (the details, the links) waits for a pause. */
    void search(String query, boolean typing) {
        final String q = query.trim();
        final int seq = ++searchSeq;
        final long asked = System.currentTimeMillis();
        cancelSearch();   // the search before this one stops waiting for a pause, and for its answers
        searchQuery = q;
        searchError = "";
        searchMeant = "";
        searchWide = false;
        moreOf = null;
        moreDry = false;
        if (q.isEmpty()) {   // nothing typed: what is popular among the tabs' titles, for the filters chosen
            searching = false;
            synchronized (searchAnswers) { searchAnswers.clear(); }   // the page was opened or cleared: the next words are asked afresh
            searchIo.execute(searchDetailed::clear);
            publish(popular(), "");
            return;
        }
        searching = true;
        searchIo.execute(() -> {
            searchOf.set(seq);
            try {
                look(q, seq, typing, searchKind, searchLang, searchGenres);
            } catch (Exception e) {
                if (seq == searchSeq) {
                    searchError = e.getMessage() == null ? e.toString() : e.getMessage();
                    AppLog.w("search: " + e.getMessage());
                }
            } finally {
                searchOf.remove();
                if (seq == searchSeq) {
                    searching = false;
                    notifyListeners();
                    AppLog.w("search results after " + (System.currentTimeMillis() - asked) + " ms");
                }
            }
        });
    }

    /** One search with these filters; with nothing left by them, once more without (searchWide says so). */
    private void look(final String q, final int seq, boolean typing, final String onlyKind, final String onlyLang, final String onlyGenres) throws Exception {
        if (seq != searchSeq) return;   // more letters came while it waited
        // TMDB's search puts a known title far down while its name is half typed ("aya": Ayan on page 6, behind
        // every unknown "Aya"), so up to 8 pages of each kind are ranked here: as many as TMDB has (a whole
        // name has one), and two for a letter or two.
        String[] kinds = onlyKind.isEmpty() ? new String[] {"movie", "tv"} : new String[] {onlyKind};
        int deep = q.length() < 3 ? Math.min(2, SEARCH_PAGES) : SEARCH_PAGES;
        List<Future<JSONObject>> pages = new ArrayList<>();
        List<String> pageKinds = new ArrayList<>(Arrays.asList(kinds));
        for (String kind : kinds) pages.add(askPage(q, kind, 1, seq));
        String otherKind = onlyKind.isEmpty() ? null : onlyKind.equals("movie") ? "tv" : "movie";
        Future<JSONObject> twin = otherKind == null ? null : askPage(q, otherKind, 1, seq);
        int total = 1;
        Future<JSONObject> person = q.length() < 4 ? null : searchPages.submit(forSearch(seq, () -> byPerson(q)));
        Future<JSONObject> theme = q.length() < 4 ? null : searchPages.submit(forSearch(seq, () -> byKeyword(q, kinds, onlyLang, onlyGenres)));
        Set<String> yours = new HashSet<>(Tabs.languages());   // what this home watches
        Map<String, Pick> found = new LinkedHashMap<>();
        Exception failed = null;
        // The first page of each kind shows at once; the rest (a round trip later) puts the list in its final order.
        for (int n = 0; n < pages.size(); n++) {
            try {
                JSONObject o = pages.get(n).get();
                take(o.getJSONArray("results"), pageKinds.get(n), q, null, onlyKind, onlyLang, onlyGenres, yours, found);
                if (n < kinds.length) total = Math.max(total, o.optInt("total_pages", 1));
                for (int page = 2; n < kinds.length && page <= Math.min(deep, o.optInt("total_pages", 1)); page++) {
                    pages.add(askPage(q, kinds[n], page, seq));
                    pageKinds.add(kinds[n]);
                }
            } catch (Exception e) {   // a page lost: the others still count
                failed = e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
            }
            if (n == kinds.length - 1) {
                if (seq != searchSeq) return;
                if (!found.isEmpty()) publish(best(found), q);
            }
        }
        if (seq != searchSeq) return;
        if (twin != null) {   // Movies only, and a known series is named exactly so (Fargo, Dark): it shows too, or nothing says it is there
            try {
                Map<String, Pick> theirs = new LinkedHashMap<>();
                take(twin.get().getJSONArray("results"), otherKind, q, null, "", onlyLang, onlyGenres, yours, theirs);
                for (Pick p : theirs.values()) if (p.votes >= KNOWN_VOTES && Titles.fit(q, p.title) >= 2.5) found.put(key(p), p);
            } catch (Exception e) {
                AppLog.w("search “" + q + "” among the other kind: " + e.getMessage());
            }
        }
        if (person != null) {   // an actor's or a director's name: their best known titles
            try {
                JSONObject who = person.get();
                if (who != null) {
                    JSONArray theirs = who.getJSONArray("results");
                    int named = 0;
                    for (Pick p : found.values()) if (p.named) named++;
                    // the room the titles named so leave: a full name fits no title, and gets the page
                    for (int room = Math.max(PERSON_TITLES, SEARCH_MAX - named); theirs.length() > room; ) theirs.remove(theirs.length() - 1);
                    take(theirs, null, q, who.getString("name"), onlyKind, onlyLang, onlyGenres, yours, found);
                }
            } catch (Exception e) {
                AppLog.w("search by person “" + q + "”: " + e.getMessage());
            }
        }
        if (theme != null) {   // a theme TMDB tags titles with ("bank robbery", "slice of life"): its best known ones
            try {
                JSONObject what = theme.get();
                if (what != null) {
                    String name = what.getString("name");
                    Map<String, Pick> themed = new LinkedHashMap<>();
                    take(what.getJSONArray("results"), null, name, name, onlyKind, onlyLang, onlyGenres, yours, themed);
                    for (Pick p : themed.values()) {
                        p.rank -= 3 * (Titles.fit(name, name) - 1);   // as a title with the words in its name: one named so, or starting so, stays ahead
                        p.named = false;
                        Pick had = found.get(key(p));
                        if (had == null || had.rank < p.rank) found.put(key(p), p);
                    }
                    AppLog.w("search by theme “" + name + "”: " + themed.size());
                }
            } catch (Exception e) {
                AppLog.w("search by theme “" + q + "”: " + e.getMessage());
            }
        }
        String looser = Titles.looser(q);
        boolean fits = false;
        for (Pick p : found.values()) fits |= p.named;
        if (!fits && !looser.equals(q.toLowerCase(Locale.ROOT))) {   // nothing is named so: the plainer spelling (Ayyan → Ayan)
            List<Future<JSONObject>> again = new ArrayList<>();
            for (String kind : kinds) again.add(askPage(looser, kind, 1, seq));
            for (int n = 0; n < again.size(); n++) {
                try {
                    take(again.get(n).get().getJSONArray("results"), kinds[n], looser, null, onlyKind, onlyLang, onlyGenres, yours, found);
                } catch (Exception e) {
                    AppLog.w("search “" + looser + "”: " + e.getMessage());
                }
            }
            for (Pick p : found.values()) fits |= p.named;
        }
        if (seq != searchSeq) return;
        boolean paused = !typing;   // while typing, what follows waits once for a pause
        // Nothing well known is named so (nothing at all, or an unknown film that happens to be): a slip, maybe.
        boolean known = false;
        for (Pick p : found.values()) known |= p.named && p.votes >= KNOWN_VOTES;
        if (!known && q.length() >= 4) {
            if (!paused && !found.isEmpty()) {   // with nothing to show there is nothing to wait for
                publish(best(found), q);
                if (!quiet(seq)) return;
                paused = true;
            }
            try {
                String meant = nearly(q, onlyKind, onlyLang, onlyGenres, yours, found);
                if (!fits && meant != null && !found.isEmpty()) searchMeant = meant;
            } catch (Exception e) {
                AppLog.w("search near “" + q + "”: " + e.getMessage());
            }
        }
        if (seq != searchSeq) return;
        if (found.isEmpty() && failed != null) throw failed;   // the lost page may have had it: not "Nothing found"
        if (found.isEmpty() && !(onlyKind + onlyLang + onlyGenres).isEmpty()) {   // the filters hide it, maybe (a Telugu film, with Tamil chosen)
            searchWide = true;   // said only over results: with none either way it is "Nothing found"
            look(q, seq, typing, "", "", "");
            return;
        }
        final List<Pick> list = best(found);
        keepDetails(list);
        moreOf = new String[] {q, onlyKind, onlyLang, onlyGenres};
        morePage = deep;
        moreTotal = total;
        publish(list, q);
        final boolean wait = !paused;
        final int all = found.size();
        final long began = System.currentTimeMillis();
        // On their own thread: a filter changed meanwhile shows its results at once, not after the request in flight here.
        searchFill.execute(() -> {
            searchOf.set(seq);
            try {
                fill(list, q, seq, wait, all, began);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                searchOf.remove();
            }
        });
    }

    /** A result of the words before these keeps its details; true when one did. */
    private boolean keepDetails(List<Pick> list) {
        boolean kept = false;
        for (int i = 0; i < list.size(); i++) {
            Pick p = list.get(i), had = searchDetailed.get(key(p));
            if (had == null || had == p) continue;
            had.rank = p.rank;
            had.named = p.named;
            list.set(i, had);
            kept = true;
        }
        return kept;
    }

    /** Each result's details and link, one at a time; the search that follows stops it after the one in flight. */
    private void fill(List<Pick> list, String q, int seq, boolean wait, int all, long began) throws InterruptedException {
        if (wait && !quiet(seq)) return;
        if (seq != searchSeq) return;
        boolean kept = keepDetails(list), whole;   // the one the search before this was still asking for
        synchronized (results) { whole = results.size() <= list.size(); }   // not over the rows searchMore added meanwhile
        if (kept && whole) publish(list, q);
        int asked = 0;
        for (Pick p : list) {
            if (seq != searchSeq) return;
            p.verdict = Account.verdict(context, key(p));
            if (searchDetailed.containsKey(key(p))) continue;
            try {
                fetchDetails(p);
                if (seq != searchSeq) return;   // closed mid-way, maybe: its details are not kept, and its link is not asked
                // The first few results without a service on the TV ask JustWatch too (0.8 s each: not all fifteen).
                if (p.pkg != null || (out(p) && asked++ < 5)) findLink(p);
                searchDetailed.put(key(p), p);
            } catch (Exception e) {
                if (seq != searchSeq) return;
                AppLog.w("search details “" + p.title + "”: " + e.getMessage());
            }
            if (seq != searchSeq) return;
            notifyListeners();   // its details are in; the order stays (Stremio plays what no app has)
        }
        AppLog.w("search “" + q + "”: " + list.size() + " of " + all + " shown" + (searchMeant.isEmpty() ? "" : ", meant “" + searchMeant + "”") + ", details " + (System.currentTimeMillis() - began) + " ms");
    }

    private Future<JSONObject> askPage(String q, String kind, int page, int seq) throws IOException {
        final String path = "/search/" + kind + "?query=" + URLEncoder.encode(q, "UTF-8") + "&language=" + lang() + "&include_adult=false&page=" + page;
        return searchPages.submit(forSearch(seq, () -> searchGet(path)));
    }

    /** A search's answer (TMDB's by its path, another service's by its address), asked once while the Search page is used. */
    private JSONObject searchGet(String path) throws IOException, org.json.JSONException {
        synchronized (searchAnswers) {
            JSONObject o = searchAnswers.get(path);
            if (o != null) return o;
        }
        JSONObject o = path.startsWith("https://") ? new JSONObject(page(path)) : get(path);
        synchronized (searchAnswers) { searchAnswers.put(path, o); }
        return o;
    }

    /** Waits for a pause in the typing; false when another search began meanwhile. */
    private boolean quiet(int seq) throws InterruptedException {
        long until = System.currentTimeMillis() + TYPING_PAUSE_MS;
        synchronized (searchQuiet) {
            for (long left = TYPING_PAUSE_MS; seq == searchSeq && left > 0; left = until - System.currentTimeMillis()) searchQuiet.wait(left);
        }
        return seq == searchSeq;
    }

    private static final String IMDB_SUGGEST = "https://v3.sg.media-imdb.com/suggestion/x/";
    private static final int NEAR_MAX = 3;

    /**
     * The titles named nearly as the words (a letter wrong or missing, a space too many or too few), which TMDB's search
     * never finds: the suggestions of IMDb's search box, which forgives those, each then asked of TMDB by its IMDb id.
     * Into `found`, placed as a title whose name starts with the words. Returns the nearest one's name, or null.
     */
    private String nearly(String q, String onlyKind, String onlyLang, String onlyGenres, Set<String> yours, Map<String, Pick> found) throws IOException, org.json.JSONException {
        JSONArray all = searchGet(IMDB_SUGGEST + URLEncoder.encode(Titles.plain(q).replace(' ', '_'), "UTF-8") + ".json").optJSONArray("d");
        String meant = null;
        int asked = 0;
        for (int i = 0; all != null && i < all.length() && asked < NEAR_MAX; i++) {
            JSONObject o = all.getJSONObject(i);
            String id = o.optString("id"), name = o.optString("l"), type = o.optString("qid");
            if (!id.startsWith("tt") || !Arrays.asList("movie", "tvSeries", "tvMiniSeries", "tvMovie").contains(type) || !Titles.near(q, name)) continue;
            if (meant == null) meant = name;
            boolean have = false;
            for (Pick p : found.values()) have |= Titles.fit(name, p.title) >= 2.5;
            if (have) continue;
            asked++;
            JSONObject there = searchGet("/find/" + id + "?external_source=imdb_id&language=" + lang());
            JSONArray both = new JSONArray();
            for (String list : new String[] {"movie_results", "tv_results"}) {
                JSONArray a = there.optJSONArray(list);
                for (int j = 0; a != null && j < a.length(); j++) {
                    JSONObject t = a.getJSONObject(j);
                    if (Kids.check(this, t.optString("media_type") + ":" + t.optInt("id"))) both.put(t);
                }
            }
            Map<String, Pick> near = new LinkedHashMap<>();
            take(both, null, name, name, onlyKind, onlyLang, onlyGenres, yours, near);
            for (Pick p : near.values()) {
                p.rank -= 3 * (Titles.fit(name, name) - 2);   // as a title that starts with the words: one named exactly so stays ahead
                Pick had = found.get(key(p));
                if (had == null || had.rank < p.rank) found.put(key(p), p);
            }
        }
        return meant;
    }

    /**
     * TMDB's titles into `found`, ranked: by their own name, or by `person`'s (their credits; each says its kind).
     * A title found both ways keeps its better place.
     */
    private void take(JSONArray a, String pageKind, String q, String person, String onlyKind, String onlyLang, String onlyGenres, Set<String> yours, Map<String, Pick> found) throws org.json.JSONException {
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            String kind = pageKind != null ? pageKind : o.optString("media_type");
            if (!kind.equals("movie") && !kind.equals("tv")) continue;
            if (!onlyKind.isEmpty() && !onlyKind.equals(kind)) continue;
            if (!onlyLang.isEmpty() && !onlyLang.equals(o.optString("original_language"))) continue;
            if (!onlyGenres.isEmpty()) {
                List<String> genres = new ArrayList<>();
                JSONArray ids = o.optJSONArray("genre_ids");
                for (int g = 0; ids != null && g < ids.length(); g++) genres.add("g:" + ids.optInt(g));
                if (!Genres.fits(onlyGenres, kind, genres)) continue;
            }
            if (Config.HIDE_ANIMATION && animated(o)) continue;
            Pick p = new Pick();
            p.id = o.optInt("id");
            p.kind = kind;
            p.title = o.optString(kind.equals("movie") ? "title" : "name");
            String backdrop = o.optString("backdrop_path", ""), poster = o.optString("poster_path", "");
            p.backdrop = backdrop.isEmpty() || "null".equals(backdrop) ? null : chosen(kind, p.id, backdrop);
            p.poster = poster.isEmpty() || "null".equals(poster) ? null : poster;
            p.lang = o.optString("original_language", "");
            p.popularity = o.optDouble("popularity", 0);
            p.votes = o.optInt("vote_count");
            p.setScore(o.optDouble("vote_average", 0));
            p.releasedAt = date(o.optString(kind.equals("movie") ? "release_date" : "first_air_date"));
            String original = o.optString(kind.equals("movie") ? "original_title" : "original_name");
            p.rank = Titles.searchRank(q, person != null ? person : p.title, person != null ? "" : original, o.optInt("vote_count"), p.popularity, p.releasedAt, System.currentTimeMillis())
                    + (yours.contains(p.lang) ? 1.5 : 0);
            p.named = Titles.fit(q, person != null ? person : p.title) >= 1 || (person == null && Titles.fit(q, original) >= 1);
            Pick had = found.get(key(p));
            if (had == null || had.rank < p.rank) found.put(key(p), p);
        }
    }

    private static final int PERSON_TITLES = 6;   // a person's titles shown at least, however many titles are named as the words

    /**
     * The best known person TMDB finds whose name fits the words, as {name, results: their most voted titles, a page of them at most}
     * (a director's films, an actor's leading roles), or null. From 4 letters on: "vik" is somebody's whole first name.
     */
    private JSONObject byPerson(String q) throws IOException, org.json.JSONException {
        JSONArray people = searchGet("/search/person?query=" + URLEncoder.encode(q, "UTF-8") + "&include_adult=false&page=1").getJSONArray("results");
        JSONObject who = null;
        for (int i = 0; i < people.length(); i++) {
            JSONObject o = people.getJSONObject(i);
            if (Titles.fit(q, o.optString("name")) < 1 && Titles.fit(q, o.optString("original_name")) < 1) continue;
            if (who == null || o.optDouble("popularity", 0) > who.optDouble("popularity", 0)) who = o;
        }
        if (who == null) return null;
        boolean directs = !"Acting".equals(who.optString("known_for_department"));   // a writer-director too
        JSONObject credits = get("/person/" + who.optInt("id") + "/combined_credits?language=" + lang());
        JSONArray all = credits.optJSONArray(directs ? "crew" : "cast");
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject o = all.getJSONObject(i);
            if (directs && !"Director".equals(o.optString("job"))) continue;
            if (talk(o) || (!directs && o.optInt("order", 99) > 4)) continue;   // a guest on a talk show, or a small part in a famous film, isn't theirs
            list.add(o);
        }
        list.sort((x, y) -> Integer.compare(y.optInt("vote_count"), x.optInt("vote_count")));
        JSONArray top = new JSONArray();
        for (int i = 0; i < list.size() && i < SEARCH_MAX; i++) top.put(list.get(i));
        return new JSONObject().put("name", who.optString("name")).put("results", top);
    }

    private static final int THEME_TITLES = 9;   // of the 15 shown: room stays for the titles named so

    /**
     * The TMDB keyword named as the words, or starting with them ("bank robber" finds "bank robbery"), as {name,
     * results: its 9 most voted titles of `kinds`, each with its media_type}, or null. The filters go to TMDB, so the 9 are of them.
     */
    private JSONObject byKeyword(String q, String[] kinds, String onlyLang, String onlyGenres) throws IOException, org.json.JSONException {
        JSONArray keywords = searchGet("/search/keyword?query=" + URLEncoder.encode(q, "UTF-8") + "&page=1").getJSONArray("results");
        JSONObject what = null;
        for (int i = 0; i < keywords.length(); i++) {
            JSONObject o = keywords.getJSONObject(i);
            double fit = Titles.fit(q, o.optString("name"));
            if (fit >= 2 && (what == null || fit > Titles.fit(q, what.optString("name")))) what = o;
        }
        if (what == null) return null;
        List<JSONObject> list = new ArrayList<>();
        for (String kind : kinds) {
            String with = withGenres(onlyGenres, kind);
            if (with == null) continue;   // TMDB has none of the chosen genres for this kind
            JSONArray a = get("/discover/" + kind + "?with_keywords=" + what.optInt("id") + "&sort_by=vote_count.desc&include_adult=false&language=" + lang()
                    + (onlyLang.isEmpty() ? "" : "&with_original_language=" + onlyLang) + with).getJSONArray("results");
            for (int i = 0; i < a.length(); i++) list.add(a.getJSONObject(i).put("media_type", kind));
        }
        list.sort((x, y) -> Integer.compare(y.optInt("vote_count"), x.optInt("vote_count")));
        JSONArray top = new JSONArray();
        for (int i = 0; i < list.size() && i < THEME_TITLES; i++) top.put(list.get(i));
        return new JSONObject().put("name", what.optString("name")).put("results", top);
    }

    /** TMDB's Talk (10767), News (10763) and Reality (10764) genres. */
    private static boolean talk(JSONObject o) {
        JSONArray genres = o.optJSONArray("genre_ids");
        for (int i = 0; genres != null && i < genres.length(); i++) {
            int g = genres.optInt(i);
            if (g == 10767 || g == 10763 || g == 10764) return true;
        }
        return false;
    }

    /** The first rows of what was found, the best first (stable: TMDB's order among equals); the rest waits in searchRanked. */
    private List<Pick> best(Map<String, Pick> found) {
        List<Pick> list = new ArrayList<>(found.values());
        list.sort((x, y) -> Double.compare(y.rank, x.rank));
        searchRanked = list;
        return list.size() > SEARCH_STEP ? new ArrayList<>(list.subList(0, SEARCH_STEP)) : list;
    }

    private void publish(List<Pick> list, String q) {
        thumbGen++;
        synchronized (results) {
            results.clear();
            results.addAll(list);
            resultsQuery = q;
        }
        notifyListeners();
    }

    /** The Search page before you type: the tabs' titles (known in full already) that pass its filters, the best known and newest first. */
    private List<Pick> popular() {
        Map<String, Pick> found = new LinkedHashMap<>();
        Set<String> seen = Account.seen(context);
        long now = System.currentTimeMillis();
        for (List<Pick> list : lists.values()) {
            for (Pick p : new ArrayList<>(list)) {
                if (p.id < 0 || !p.detailed || p.upcoming() || seen.contains(key(p)) || found.containsKey(key(p))) continue;
                if (!searchKind.isEmpty() && !searchKind.equals(p.kind)) continue;
                if (!searchLang.isEmpty() && !searchLang.equals(p.lang)) continue;
                if (!Genres.fits(searchGenres, p.kind, p.features)) continue;
                p.rank = Titles.searchRank("", p.title, "", p.imdbVotes, p.popularity, p.releasedAt, now);
                found.put(key(p), p);
            }
        }
        return best(found);
    }

    /** The words the results on the page answer; "" while they are the popular titles. */
    String resultsQuery() { return resultsQuery; }

    private static final int RECENT_SEARCHES = 6;

    /** What you searched for lately, the newest first (kept across restarts). */
    List<String> recentSearches() {
        String s = cache.getString("recentSearches", "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split("\n")));
    }

    /** A search you meant (a result opened, or said aloud): first of the recent ones, once. */
    void rememberSearch(String query) {
        String q = query.trim().replace('\n', ' ');
        if (q.isEmpty()) return;
        List<String> list = recentSearches();
        list.removeIf(x -> x.equalsIgnoreCase(q));
        list.add(0, q);
        while (list.size() > RECENT_SEARCHES) list.remove(list.size() - 1);
        cache.edit().putString("recentSearches", String.join("\n", list)).apply();
    }

    /** The results so far (a copy), the best match first. */
    List<Pick> results() {
        synchronized (results) {
            List<Pick> out = new ArrayList<>(results);
            if (Kids.on()) out.removeIf(p -> !Kids.may(p));
            return out;
        }
    }

    String searchQuery() { return searchQuery; }
    boolean searching() { return searching; }
    String searchError() { return searchError; }
    /** The name the results are for, when nothing is named as the words were typed ("Vrishakarma": "Vrushakarma"); else "". */
    String searchMeant() { return searchMeant; }
    /** The filters left nothing: the results are the ones without them. */
    boolean searchWide() { return searchWide; }

    // MARK: - The Info page's rows under its tiles: the film's collection, and more like it

    /** `parts`: the collection's films by release date, it included (empty: none, or only one); `more`: Related's row. */
    static final class InfoRows {
        final String collection;
        final List<Pick> parts, more;
        List<Season> seasons = new ArrayList<>();   // a series': without the specials
        Pick origin;      // an anime made from another series (AniList's "parent"), as TMDB has it; null: none
        boolean franchise;   // `parts` are a film's franchise (it is in no collection: a reboot), not a numbered collection
        boolean reedit;   // TMDB says it is that series cut again, not a new story
        private Pick self;   // the series itself and its names, for its franchise (asked after these rows are in)
        private String original = "";
        private boolean anime;

        InfoRows(String collection, List<Pick> parts, List<Pick> more) {
            this.collection = collection;
            this.parts = parts;
            this.more = more;
        }

        boolean any() { return !parts.isEmpty() || !more.isEmpty(); }
    }

    /** A collection's films and an anime's series, in the order they came out (Part 1 first: the order to watch them in); the ones without a date yet (announced) last. */
    private static final java.util.Comparator<Pick> OLDEST = (x, y) -> Long.compare(x.releasedAt == 0 ? Long.MAX_VALUE : x.releasedAt, y.releasedAt == 0 ? Long.MAX_VALUE : y.releasedAt);
    /** A film's franchise (other takes on it, no numbers): the latest first, since a reboot's nearest relatives are the recent ones. */
    private static final java.util.Comparator<Pick> NEWEST = OLDEST.reversed();

    private static final int RELATED_KEPT = 24;   // titles' rows kept in memory: Back to a page shows them at once
    private final Map<String, InfoRows> related = new LinkedHashMap<String, InfoRows>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, InfoRows> e) { return size() > RELATED_KEPT; }
    };
    private final Set<String> relatedPending = new HashSet<>();
    private final ExecutorService relatedIo = Ui.background(1);

    /** `p`'s rows if they are in (else null: asked in the background, the listeners hear; a failure waits a minute). */
    InfoRows related(Pick p) {
        if (p == null || p.id <= 0 || Keys.tmdb().isEmpty()) return null;
        final String k = key(p);
        synchronized (related) {
            InfoRows r = related.get(k);
            if (r != null) return r;
            if (failedLately("r:" + k, IMAGE_WAIT) || !relatedPending.add(k)) return null;
        }
        final String kind = p.kind, lang = p.lang == null ? "" : p.lang;
        final int id = p.id;
        relatedIo.execute(() -> {
            try {
                InfoRows r = fetchRelated(kind, id, lang);
                synchronized (related) { related.put(k, r); }
                AppLog.w("related " + k + ": " + r.parts.size() + " in its collection, " + r.more.size() + " more like it");
                notifyListeners();
                if (r.anime && r.self != null) {   // its franchise takes several requests: the rows above don't wait for it
                    try {
                        InfoRows f = franchise(r);
                        if (f != null) {
                            synchronized (related) { related.put(k, f); }
                            AppLog.w("franchise of " + k + ": " + f.parts.size() + " series" + (f.origin == null ? "" : ", from “" + f.origin.title + "”"));
                            notifyListeners();
                        }
                    } catch (Exception e) {
                        AppLog.w("franchise of " + k + ": " + e.getMessage());
                    }
                }
            } catch (Exception e) {
                failed.put("r:" + k, System.currentTimeMillis());
                AppLog.w("related " + k + ": " + e.getMessage());
            } finally {
                synchronized (related) { relatedPending.remove(k); }
            }
        });
        return null;
    }

    private InfoRows fetchRelated(String kind, int id, String lang) throws Exception {
        boolean tv = kind.equals("tv");
        JSONObject o = get("/" + kind + "/" + id + "?language=" + lang() + "&append_to_response=recommendations" + (tv ? ",keywords" : ""));
        if (lang.isEmpty()) lang = o.optString("original_language", "");
        Set<Integer> genres = new LinkedHashSet<>();   // in TMDB's order: the leading ones say what it is
        JSONArray gs = o.optJSONArray("genres");
        for (int i = 0; gs != null && i < gs.length(); i++) genres.add(gs.getJSONObject(i).optInt("id"));
        Set<Integer> exclude = new HashSet<>();
        exclude.add(id);
        List<Pick> parts = new ArrayList<>();
        String name = "";
        JSONObject in = kind.equals("movie") ? o.optJSONObject("belongs_to_collection") : null;
        if (in != null && in.optInt("id") > 0) {
            try {
                JSONObject c = get("/collection/" + in.optInt("id") + "?language=" + lang());
                name = c.optString("name", in.optString("name", ""));
                JSONArray a = c.optJSONArray("parts");
                for (int i = 0; a != null && i < a.length(); i++) {
                    Pick part = brief(a.getJSONObject(i), "movie");
                    if (part != null) parts.add(part);
                }
                parts.sort(OLDEST);
                if (parts.size() < 2) parts.clear();
                for (Pick part : parts) exclude.add(part.id);
            } catch (Exception e) {   // the collection lost: "More like this" still shows
                AppLog.w("collection " + in.optInt("id") + ": " + e.getMessage());
            }
        }
        Map<Integer, Pick> byId = new HashMap<>();
        List<Related.Item> recs = items(o.optJSONObject("recommendations"), kind, byId);
        boolean franchise = false;
        if (kind.equals("movie") && in == null) {
            try {
                List<Pick> films = franchise(o, byId);
                if (films != null) {
                    parts = films;
                    franchise = true;
                    for (Pick part : parts) exclude.add(part.id);   // not again in "More like this"
                }
            } catch (Exception e) {   // the franchise lost: "More like this" still shows
                AppLog.w("franchise of movie:" + id + ": " + e.getMessage());
            }
        }
        for (Pick r : byId.values()) if (Feedback.DOWN.equals(Account.verdict(context, key(r)))) exclude.add(r.id);   // you said Not interested
        List<Related.Item> kept = Related.keep(lang, genres, recs, exclude), discover = new ArrayList<>();
        if (Related.wantsTopUp(lang, kept) && !genres.isEmpty()) {
            try {
                Set<Integer> have = new HashSet<>(exclude);
                for (Related.Item it : kept) have.add(it.id);
                for (String with : Related.discoverQueries(genres)) {   // wider only while the row is short
                    if (discover.size() >= Related.POOL) break;
                    for (Related.Item it : items(get("/discover/" + kind + "?with_original_language=" + lang + "&with_genres=" + URLEncoder.encode(with, "UTF-8")
                            + "&sort_by=vote_count.desc&vote_count.gte=10&include_adult=false&language=" + lang()), kind, byId)) {   // 10 votes: not an announced project with the same genres
                        if (have.add(it.id) && Related.fits(genres, it)) discover.add(it);
                    }
                }
                Related.rankDiscover(genres, discover);
                for (Related.Item it : discover) if (Feedback.DOWN.equals(Account.verdict(context, kind + ":" + it.id))) exclude.add(it.id);
            } catch (Exception e) {   // TMDB's own list alone, then
                AppLog.w("related top-up: " + e.getMessage());
            }
        }
        List<Pick> more = new ArrayList<>();
        for (Related.Item it : Related.merge(lang, genres, kept, discover, exclude)) more.add(byId.get(it.id));
        InfoRows rows = new InfoRows(name, parts, more);
        rows.franchise = franchise;
        if (tv) {
            JSONArray ss = o.optJSONArray("seasons");
            for (int i = 0; ss != null && i < ss.length(); i++) {
                JSONObject se = ss.getJSONObject(i);
                if (se.optInt("season_number") > 0 && se.optInt("episode_count") > 0) rows.seasons.add(new Season(se.optInt("season_number"), se.optString("name", ""), se.optInt("episode_count"),
                        se.optString("air_date", "").length() >= 4 && !se.isNull("air_date") ? se.optString("air_date").substring(0, 4) : ""));
            }
            rows.self = brief(o, "tv");
            rows.original = o.optString("original_name", "");
            rows.anime = genres.contains(16) && "ja".equals(o.optString("original_language"));
            JSONObject kw = o.optJSONObject("keywords");
            JSONArray words = kw == null ? null : kw.optJSONArray("results");
            for (int i = 0; words != null && i < words.length(); i++) {
                String word = words.getJSONObject(i).optString("name");
                rows.reedit |= word.equals("edited from tv series") || word.equals("remake");
            }
        }
        return rows;
    }

    // MARK: - A film in no collection (a reboot): the collections named as it, when its own recommendations confirm one

    private static final int NAMED_MAX = 3;

    /**
     * The franchise's films the latest first, `o` included: the collections named as the film and the same-named films among its
     * recommendations (`recs`). null: no collection is named so, or none of their films is recommended with it (a
     * namesake: The Avengers of 1998 and Marvel's).
     */
    private List<Pick> franchise(JSONObject o, Map<Integer, Pick> recs) throws Exception {
        String title = o.optString("title", ""), original = "en".equals(o.optString("original_language")) ? o.optString("original_title", title) : title;
        Set<String> names = new HashSet<>(Arrays.asList(Related.franchise(title), Related.franchise(original)));
        names.remove("");
        if (names.isEmpty()) return null;
        // shortcut: collections are matched by their English names, so a film from another language finds its own only on a TV in English; ask in the title's language too if one is missed
        JSONArray found = get("/search/collection?query=" + URLEncoder.encode(original.replaceAll(":.*", "").trim(), "UTF-8")).optJSONArray("results");
        Map<Integer, Pick> films = new LinkedHashMap<>();
        boolean confirmed = false;
        int asked = 0;
        for (int i = 0; found != null && i < found.length() && asked < NAMED_MAX; i++) {
            JSONObject c = found.getJSONObject(i);
            if (!names.contains(Related.collection(c.optString("name")))) continue;
            asked++;
            JSONArray a = get("/collection/" + c.optInt("id") + "?language=" + lang()).optJSONArray("parts");
            for (int j = 0; a != null && j < a.length(); j++) {
                Pick part = brief(a.getJSONObject(j), "movie");
                if (part == null) continue;
                films.put(part.id, part);
                confirmed |= recs.containsKey(part.id);
            }
        }
        if (!confirmed) return null;
        for (Pick r : recs.values()) if (!films.containsKey(r.id) && names.contains(Related.franchise(r.title))) films.put(r.id, r);   // the other reboots
        Pick self = brief(o, "movie");
        if (self != null) films.put(self.id, self);
        List<Pick> parts = new ArrayList<>(films.values());
        parts.sort(NEWEST);
        return parts;
    }

    // MARK: - An anime's franchise (TMDB's collections are films only): AniList's relations, each found again on TMDB

    private static final int FRANCHISE_MAX = 12;
    private static final String ANILIST = "query($s:String){Page(perPage:6){media(search:$s,type:ANIME){...f relations{edges{relationType node{...f relations{edges{relationType node{...f}}}}}}}}}"
            + " fragment f on Media{id type format title{english romaji} startDate{year}}";

    /** `r` with the franchise's series by date in `parts` and the series it was made from; null: AniList doesn't know it, or it stands alone. */
    private InfoRows franchise(InfoRows r) throws Exception {
        Pick self = r.self;
        JSONObject me = null;
        for (String name : new String[] {self.title, r.original}) {   // AniList finds "Naruto Shippūden" only by its Japanese name
            if (me != null || name == null || name.isEmpty()) continue;
            JSONObject reply = Watching.postJson("https://graphql.anilist.co", new JSONObject().put("query", ANILIST).put("variables", new JSONObject().put("s", name)));
            JSONObject data = reply.optJSONObject("data"), page = data == null ? null : data.optJSONObject("Page");
            JSONArray media = page == null ? null : page.optJSONArray("media");
            for (int i = 0; media != null && i < media.length(); i++) {   // the series of that name and year; else the first series of that name
                JSONObject m = media.getJSONObject(i);
                if (!series(m)) continue;
                JSONObject start = m.optJSONObject("startDate");
                boolean year = start != null && start.optInt("year") == self.year;
                if (me == null || year) me = m;
                if (year) break;
            }
        }
        if (me == null) return null;
        // Its relations, then theirs: Beerus → Dragon Ball Super, Z, Kai → Dragon Ball, GT. Series only (no films, specials or manga).
        Map<Integer, JSONObject> nodes = new LinkedHashMap<>();
        int parent = 0;
        List<JSONObject> near = edges(me);
        for (JSONObject e : near) {
            JSONObject n = e.optJSONObject("node");
            if (n == null || !series(n) || crossover(e)) continue;
            nodes.put(n.optInt("id"), n);
            if (parent == 0 && "PARENT".equals(e.optString("relationType"))) parent = n.optInt("id");
        }
        for (JSONObject e : near) {
            JSONObject n = e.optJSONObject("node");
            if (n == null || crossover(e)) continue;
            for (JSONObject e2 : edges(n)) {
                JSONObject n2 = e2.optJSONObject("node");
                if (n2 != null && series(n2) && !crossover(e2) && !nodes.containsKey(n2.optInt("id"))) nodes.put(n2.optInt("id"), n2);
            }
        }
        nodes.remove(me.optInt("id"));
        Map<Integer, Pick> found = new LinkedHashMap<>();
        found.put(self.id, self);
        Pick origin = null;
        int asked = 0;
        for (JSONObject n : nodes.values()) {
            if (asked++ >= FRANCHISE_MAX) break;
            JSONObject title = n.optJSONObject("title");
            String name = title == null ? "" : title.isNull("english") ? title.optString("romaji", "") : title.optString("english", "");
            name = name.replaceAll("\\s*\\(\\d{4}\\)$", "");   // AniList tells a remake apart by its year: "Dragon Ball Kai (2014)"
            if (name.isEmpty()) continue;
            JSONArray results = get("/search/tv?query=" + URLEncoder.encode(name, "UTF-8") + "&language=" + lang()).optJSONArray("results");
            JSONObject hit = null;   // the animated Japanese series of exactly that name ("Dragon Ball" finds Dragon Ball Z first), else the first one
            for (int i = 0; results != null && i < results.length(); i++) {
                JSONObject o = results.getJSONObject(i);
                if (!"ja".equals(o.optString("original_language")) || !animated(o)) continue;
                if (hit == null) hit = o;
                if (name.equalsIgnoreCase(o.optString("name"))) {
                    hit = o;
                    break;
                }
            }
            if (hit == null) continue;
            Pick p = found.get(hit.optInt("id"));
            if (p == null) {
                p = brief(hit, "tv");
                if (p != null) found.put(p.id, p);
            }
            if (p != null && p != self && n.optInt("id") == parent) origin = p;
        }
        if (found.size() < 2) return null;
        List<Pick> parts = new ArrayList<>(found.values());
        parts.sort(OLDEST);
        InfoRows out = new InfoRows("", parts, r.more);
        out.seasons = r.seasons;
        out.reedit = r.reedit;
        out.origin = origin;
        return out;
    }

    private static boolean series(JSONObject m) {
        String format = m.optString("format");
        return "ANIME".equals(m.optString("type")) && (format.equals("TV") || format.equals("ONA"));
    }

    /** A guest appearance or a loose tie (Dragon Ball → One Piece, Dr. Slump): not its franchise. */
    private static boolean crossover(JSONObject edge) {
        String type = edge.optString("relationType");
        return type.equals("CHARACTER") || type.equals("OTHER");
    }

    private static List<JSONObject> edges(JSONObject m) {
        List<JSONObject> out = new ArrayList<>();
        JSONObject rel = m.optJSONObject("relations");
        JSONArray a = rel == null ? null : rel.optJSONArray("edges");
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
        return out;
    }

    // MARK: - A series' seasons and episodes (the Info page's Episodes row), and which of them you watched

    static final class Season {
        final int number, count;
        final String name, year;   // year: when it first aired ("" when TMDB has no date)

        Season(int number, String name, int count, String year) {
            this.number = number;
            this.name = name;
            this.count = count;
            this.year = year;
        }
    }

    static final class Episode {
        int season, number, runtime;
        String name = "", overview = "";
        long airedAt;   // 0: no date yet
        double score;
        Pick still;     // carries its picture for thumb(); null without one

        boolean out() {
            return airedAt > 0 && airedAt <= System.currentTimeMillis();
        }
    }

    private static final int SEASONS_KEPT = 12;
    private final Map<String, List<Episode>> seasons = new LinkedHashMap<String, List<Episode>>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<Episode>> e) { return size() > SEASONS_KEPT; }
    };
    private final Set<String> seasonPending = new HashSet<>();   // guarded by seasons

    /** A season's episodes if they are in (else null: asked in the background, the listeners hear; a failure waits a minute). */
    List<Episode> episodes(Pick p, final int season) {
        if (p == null || p.id <= 0 || Keys.tmdb().isEmpty()) return null;
        final int id = p.id;
        final String k = id + ":" + season;
        synchronized (seasons) {
            List<Episode> list = seasons.get(k);
            if (list != null) return list;
            if (failedLately("e:" + k, IMAGE_WAIT) || !seasonPending.add(k)) return null;
        }
        detailIo.execute(() -> {   // not behind the franchise's requests
            try {
                JSONArray a = get("/tv/" + id + "/season/" + season + "?language=" + lang()).optJSONArray("episodes");
                List<Episode> list = new ArrayList<>();
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Episode e = new Episode();
                    e.season = season;
                    e.number = o.optInt("episode_number");
                    e.name = o.optString("name", "");
                    e.overview = o.isNull("overview") ? "" : o.optString("overview", "");
                    e.airedAt = date(o.optString("air_date", ""));
                    e.runtime = o.optInt("runtime");
                    e.score = o.optDouble("vote_average", 0);
                    String still = o.isNull("still_path") ? "" : o.optString("still_path", "");
                    if (!still.isEmpty()) {
                        e.still = new Pick();
                        e.still.id = o.optInt("id");
                        e.still.kind = "tv";
                        e.still.title = e.name;
                        e.still.backdrop = still;
                    }
                    list.add(e);
                }
                synchronized (seasons) { seasons.put(k, list); }
                AppLog.w("episodes of tv:" + k + ": " + list.size());
                notifyListeners();
            } catch (Exception e) {
                failed.put("e:" + k, System.currentTimeMillis());
                AppLog.w("episodes of tv:" + k + ": " + e.getMessage());
                notifyListeners();   // the row says it couldn't load them
            } finally {
                synchronized (seasons) { seasonPending.remove(k); }
            }
        });
        return null;
    }

    /** The season couldn't be had just now (asked again after a minute). */
    boolean episodesFailed(Pick p, int season) {
        return p != null && failedLately("e:" + p.id + ":" + season, IMAGE_WAIT);
    }

    // An episode's own link on the title's services, where JustWatch has one (Crunchyroll does; Netflix gives every
    // episode the series' address, so it is left out: a service counts only when its episodes' links differ).
    private static final String JW_EPISODES = "query Search($country: Country!, $language: Language!, $q: String!) {"
            + " popularTitles(country: $country, first: 6, filter: {searchQuery: $q, objectTypes: [SHOW]}) { edges { node { ... on Show {"
            + " content(country: $country, language: $language) { externalIds { tmdbId } }"
            + " seasons { content(country: $country, language: $language) { seasonNumber }"
            + " episodes { content(country: $country, language: $language) { episodeNumber }"
            + " offers(country: $country, platform: WEB) { monetizationType standardWebURL deeplinkURL(platform: ANDROID_TV) package { clearName } } } } } } } } }";
    private final Map<Integer, Map<String, String>> episodeLinks = new LinkedHashMap<Integer, Map<String, String>>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Integer, Map<String, String>> e) { return size() > 6; }
    };
    private final Set<Integer> episodeLinksPending = new HashSet<>();   // guarded by episodeLinks

    /** "season:episode:service" → that episode's link; null until they are in (the listeners hear) or when they can't be had. */
    Map<String, String> episodeLinks(final Pick p) {
        if (p == null || p.id <= 0 || p.pkg == null) return null;
        final int id = p.id;
        synchronized (episodeLinks) {
            Map<String, String> links = episodeLinks.get(id);
            if (links != null) return links;
            if (failedLately("j:" + id, 10 * 60_000L) || !episodeLinksPending.add(id)) return null;
        }
        detailIo.execute(() -> {
            try {
                Map<String, String> links = fetchEpisodeLinks(p);
                synchronized (episodeLinks) { episodeLinks.put(id, links); }
                AppLog.w("episode links of tv:" + id + ": " + links.size());
                notifyListeners();
            } catch (Exception e) {
                failed.put("j:" + id, System.currentTimeMillis());
                AppLog.w("episode links of tv:" + id + ": " + e.getMessage());
            } finally {
                synchronized (episodeLinks) { episodeLinksPending.remove(id); }
            }
        });
        return null;
    }

    private Map<String, String> fetchEpisodeLinks(Pick p) throws IOException, org.json.JSONException {
        List<String> apps = servicesOf(p);
        JSONObject body = new JSONObject().put("query", JW_EPISODES)
                .put("variables", new JSONObject().put("country", Prefs.region()).put("language", "en").put("q", p.title));
        JSONObject res = post(JUSTWATCH, body.toString());
        if (res.has("errors") && res.getJSONArray("errors").optJSONObject(0).optString("message").contains("complexity")) {
            // A long-running show (Rick and Morty: 9 seasons) times 6 titles is more than JustWatch answers: the first 2 then
            res = post(JUSTWATCH, body.put("query", JW_EPISODES.replace("first: 6", "first: 2")).toString());
        }
        if (res.has("errors")) throw new IOException("JustWatch: " + res.getJSONArray("errors").optJSONObject(0).optString("message"));
        JSONObject data = res.optJSONObject("data");
        JSONObject titles = data == null ? null : data.optJSONObject("popularTitles");
        JSONArray edges = titles == null ? null : titles.optJSONArray("edges");
        String netflix = null;   // the series on Netflix, as JustWatch links it
        Map<String, String> out = new HashMap<>();
        Map<String, Set<String>> distinct = new HashMap<>();
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject node = edges.getJSONObject(i).optJSONObject("node");
            JSONObject content = node == null ? null : node.optJSONObject("content");
            JSONObject ids = content == null ? null : content.optJSONObject("externalIds");
            if (ids == null || !String.valueOf(ids.opt("tmdbId")).equals(String.valueOf(p.id))) continue;
            JSONArray seasons = node.optJSONArray("seasons");
            for (int s = 0; seasons != null && s < seasons.length(); s++) {
                JSONObject season = seasons.getJSONObject(s), sc = season.optJSONObject("content");
                JSONArray episodes = season.optJSONArray("episodes");
                for (int e = 0; sc != null && episodes != null && e < episodes.length(); e++) {
                    JSONObject episode = episodes.getJSONObject(e), ec = episode.optJSONObject("content");
                    JSONArray offers = episode.optJSONArray("offers");
                    for (int j = 0; ec != null && offers != null && j < offers.length(); j++) {
                        JSONObject o = offers.getJSONObject(j);
                        String type = o.optString("monetizationType");
                        if (!type.equals("FLATRATE") && !type.equals("ADS") && !type.equals("FREE")) continue;
                        JSONObject pack = o.optJSONObject("package");
                        String app = serviceOf(pack == null ? "" : pack.optString("clearName"), apps);
                        if (app == null) continue;
                        String intent = o.optString("deeplinkURL"), url = o.optString("standardWebURL");
                        String link = intent.startsWith("intent:") ? intent : url.startsWith("https://") ? url : null;   // the intent beats a web address
                        if (link == null) continue;
                        String k = sc.optInt("seasonNumber") + ":" + ec.optInt("episodeNumber") + ":" + app;
                        if (out.containsKey(k) && !link.startsWith("intent:")) continue;
                        out.put(k, link);
                        if (app.equals("netflix")) netflix = link;
                        Set<String> seen = distinct.get(app);
                        if (seen == null) distinct.put(app, seen = new HashSet<>());
                        seen.add(link);
                    }
                }
            }
            break;
        }
        for (java.util.Iterator<Map.Entry<String, String>> it = out.entrySet().iterator(); it.hasNext(); ) {   // one link for every episode: the series' page
            String k = it.next().getKey(), app = k.substring(k.lastIndexOf(':') + 1);
            if (distinct.get(app).size() < 2) it.remove();
        }
        java.util.regex.Matcher id = netflix == null ? null : NETFLIX_ID.matcher(netflix);
        if (id != null && id.find()) {   // Netflix: one address for every episode on JustWatch; its own page has each one's id
            try {
                for (Map.Entry<String, String> e : Titles.netflixEpisodes(page("https://www.netflix.com/title/" + id.group(1))).entrySet()) {
                    out.put(e.getKey() + ":netflix", netflix.substring(0, id.start()) + "netflix.com/watch/" + e.getValue() + netflix.substring(id.end()));
                }
            } catch (Exception e) {
                AppLog.w("episodes of tv:" + p.id + " on Netflix: " + e);
            }
        }
        return out;
    }

    private static final java.util.regex.Pattern NETFLIX_ID = java.util.regex.Pattern.compile("netflix\\.com/(?:watch|title)/(\\d+)");

    /** A web page as a browser gets it. */
    private static String page(String url) throws IOException {
        HttpURLConnection c = searchRequest((HttpURLConnection) new URL(url).openConnection());
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
        c.setRequestProperty("Accept-Language", "en");
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            return read(c.getInputStream());
        } finally {
            searchRequests.remove(c);
            c.disconnect();
        }
    }

    private Episodes watched;   // guarded by rowLock
    private boolean watchedUnread;   // the file is there but couldn't be read
    private final Object watchedSave = new Object();

    private File watchedFile() {
        return new File(ProfileStore.dir(context), "episodes.txt");
    }

    /** The episodes you watched (read once, a small file). After changing it: watchedChanged(). */
    Episodes watched() {
        synchronized (rowLock) {
            if (watched == null) {
                String text = "";
                File f = watchedFile();
                if (f.exists()) try (FileInputStream in = new FileInputStream(f)) { text = read(in); } catch (IOException e) { watchedUnread = true; }
                watched = Episodes.parse(text, f.lastModified());
            }
            return watched;
        }
    }

    void watchedChanged() {
        // Now, not once saved: rowIo can be busy for a while, and an import meanwhile must know what you took off.
        Map<Long, Boolean> changes = watched().takeChanges();
        for (boolean on : new boolean[] {true, false}) {
            List<Long> marks = new ArrayList<>();
            for (Map.Entry<Long, Boolean> e : changes.entrySet()) if (e.getValue() == on) marks.add(e.getKey());
            SimklTv.get(context).changed(marks, on);
        }
        rowIo.execute(() -> {
            try {
                saveWatched();
            } catch (IOException e) {
                AppLog.w("episodes watched: not saved: " + e.getMessage());
                return;
            }
            Backup.changed(context);
        });
    }

    private void saveWatched() throws IOException {
        synchronized (watchedSave) {
            String text = watched().text();   // read here: two threads change it, and the older text must not land last
            File f = watchedFile(), part = new File(f.getPath() + ".part");
            //noinspection ResultOfMethodCallIgnored
            f.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if (!part.renameTo(f)) throw new IOException("can't replace the file");
        }
    }

    /** Every episode watched, for SimklTv; null: the file couldn't be read. */
    Set<Long> watchedMarks() {
        Episodes e = watched();
        synchronized (rowLock) {
            return watchedUnread ? null : e.marks();
        }
    }

    /** Episodes watched, or not any more, on Simkl; saved when it returns. */
    void marksFromSimkl(Set<Long> add, Set<Long> remove) throws IOException {
        Episodes e = watched();
        for (long m : add) if (!SimklState.isFilm(m)) e.fromSimkl(m, true);
        for (long m : remove) if (!SimklState.isFilm(m)) e.fromSimkl(m, false);
        saveWatched();
        Backup.changed(context);
    }

    /** Films or episodes came in from Simkl: what you watched leaves the rows. */
    void marksChanged() {
        io.execute(() -> {
            rankAll();
            notifyListeners();
        });
    }

    /** A results page as Related's items; each one's Pick into `byId`. */
    private static List<Related.Item> items(JSONObject page, String kind, Map<Integer, Pick> byId) {
        List<Related.Item> out = new ArrayList<>();
        JSONArray a = page == null ? null : page.optJSONArray("results");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            Pick p = o == null ? null : brief(o, kind);
            if (p == null) continue;
            Set<Integer> genres = new HashSet<>();
            JSONArray gs = o.optJSONArray("genre_ids");
            for (int j = 0; gs != null && j < gs.length(); j++) genres.add(gs.optInt(j));
            byId.put(p.id, p);
            out.add(new Related.Item(p.id, p.lang, genres));
        }
        return out;
    }

    /** A title from a TMDB list, as far as a card needs: no picture at all, or animated while those are hidden, = null. */
    private static Pick brief(JSONObject o, String kind) {
        if (o.optInt("id") <= 0 || (Config.HIDE_ANIMATION && animated(o))) return null;
        String backdrop = o.optString("backdrop_path", ""), poster = o.optString("poster_path", "");
        if ("null".equals(backdrop)) backdrop = "";
        if ("null".equals(poster)) poster = "";
        if (backdrop.isEmpty() && poster.isEmpty()) return null;
        Pick p = new Pick();
        p.id = o.optInt("id");
        p.kind = kind;
        p.title = o.optString(kind.equals("movie") ? "title" : "name");
        p.backdrop = backdrop.isEmpty() ? null : chosen(kind, p.id, backdrop);
        p.poster = poster.isEmpty() ? null : poster;
        p.lang = o.optString("original_language", "");
        p.popularity = o.optDouble("popularity", 0);
        p.setScore(o.optDouble("vote_average", 0));
        String date = o.optString(kind.equals("movie") ? "release_date" : "first_air_date", "");
        p.releasedAt = date(date);
        if (date.length() >= 4) {
            try {
                p.year = Integer.parseInt(date.substring(0, 4));
            } catch (NumberFormatException ignored) {
            }
        }
        return p;
    }

    /**
     * A card of those rows, ready for its own Info page: the same title from the tabs when it is there with its details,
     * else its details (and the services' links, as a search result's) fetched now. `done` runs on the main thread,
     * with null when they couldn't be had.
     */
    void details(Pick p, java.util.function.Consumer<Pick> done) {
        for (Pick known : all()) {
            if (known.detailed && known.id == p.id && known.kind.equals(p.kind)) {
                done.accept(known);
                return;
            }
        }
        if (p.detailed) {
            done.accept(p);
            return;
        }
        detailIo.execute(() -> {   // not behind the rows' own fetches
            Pick out = p;
            try {
                fetchDetails(p);
                p.verdict = Account.verdict(context, key(p));
                if (p.pkg != null || out(p)) findLink(p);
            } catch (Exception e) {
                AppLog.w("details “" + p.title + "”: " + e.getMessage());
                out = null;
            }
            final Pick ready = out;
            main.post(() -> done.accept(ready));
        });
    }

    /**
     * The Info page of a title no row asked JustWatch for (a card past a row's first six, detailed by its list: Resident
     * Evil from the library showed only TMDB's rating): the saved ratings and links, asked for when there are none or
     * they are old, and the listeners hear.
     */
    void ratings(Pick p) {
        if (!p.detailed) return;
        detailIo.execute(() -> {
            String had = scoresText(p);
            findLink(p);
            if (!had.equals(scoresText(p))) notifyListeners();
        });
    }

    /** A result's picture if it is ready (else null: it loads in the background and the listeners hear). */
    Thumb thumb(Pick p) {
        return thumb(p, false);
    }

    /** `tall`: the poster, whole, for a poster-shaped card (Search, the Info page's rows); the wide picture without one. */
    Thumb thumb(Pick p, boolean tall) {
        if (p == null || (p.backdrop == null && p.poster == null)) return null;
        final boolean whole = tall && p.poster != null;
        final String path = whole || p.backdrop == null ? p.poster : p.backdrop;   // a poster's middle band, when there is no backdrop
        final String key = whole ? "tall" + path : path;
        synchronized (thumbs) {
            Thumb t = thumbs.get(key);
            if (t != null) return t;
            if (failedLately("t:" + key, IMAGE_WAIT) || !thumbPending.add(key)) return null;
        }
        final int gen = thumbGen;
        thumbIo.execute(() -> {
            try {
                if (gen != thumbGen) {   // other results came while it waited its turn: a card still on the page asks again
                    synchronized (thumbs) { thumbPending.remove(key); }
                    notifyListeners();
                    return;
                }
                // TMDB's small copy, brought down to the card's own size (a poster: 268 × 402; wide: 384 × 216; two thirds of that on a 720p UI).
                Bitmap b;
                if (Jellyfin.isImage(path)) {
                    b = small(p, path);
                } else {
                    HttpURLConnection c = (HttpURLConnection) new URL("https://image.tmdb.org/t/p/" + (whole ? "w342" : "w500") + path).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(10000);
                    try (InputStream in = c.getInputStream()) {
                        b = BitmapFactory.decodeStream(in);
                    } finally {
                        c.disconnect();
                    }
                }
                if (b == null) throw new IOException("unreadable image");
                int tw = whole ? (Backdrop.W <= 1280 ? 180 : 268) : Backdrop.W <= 1280 ? 256 : HomeApps.TILE_W, th = whole ? tw * 3 / 2 : tw * 9 / 16;   // 268: Search's card, focused
                Thumb t = new Thumb(Ui.downscale(Backdrop.center(b, whole ? 2 / 3f : 16 / 9f), tw, th));
                synchronized (thumbs) { thumbs.put(key, t); }
                notifyListeners();
            } catch (IOException | RuntimeException e) {
                failed.put("t:" + key, System.currentTimeMillis());
                AppLog.w("search image: " + e.getMessage());
            } finally {
                synchronized (thumbs) { thumbPending.remove(key); }
            }
        });
        return null;
    }

    // MARK: - List cache

    private void save() {
        try {
            JSONObject all = new JSONObject();
            for (Map.Entry<String, List<Pick>> entry : lists.entrySet()) {
                JSONArray a = new JSONArray();
                for (Pick p : entry.getValue()) {
                    a.put(new JSONObject().put("jf", p.jellyfin).put("id", p.id).put("kind", p.kind).put("title", p.title).put("backdrop", p.backdrop).put("poster", p.poster).put("art", p.art).put("logo", p.logo).put("link", p.link == null ? "" : p.link)
                            .put("meta", p.meta).put("app", p.app == null ? "" : p.app).put("pkg", p.pkg == null ? "" : p.pkg)
                            .put("detailed", p.detailed).put("lang", p.lang).put("features", new JSONArray(p.features))
                            .put("genre", p.firstGenre).put("actor", p.leadActor).put("pop", p.popularity).put("released", p.releasedAt)
                            .put("score", p.score).put("trailer", p.trailer == null ? "" : p.trailer).put("imdb", p.imdbId == null ? "" : p.imdbId).put("alts", alts(p))
                            .put("ratings", scoresText(p)).put("overview", p.overview).put("director", p.director)
                            .put("cast", p.cast).put("genres", p.genres).put("cert", p.certification).put("year", p.year).put("length", p.length).put("win", p.window)
                            .put("other", p.other).put("where", p.elsewhere == null ? "" : p.elsewhere).put("rent", p.rentOn == null ? "" : p.rentOn).put("cin", p.inCinemas).put("dig", p.streamingAt).put("src", p.src).put("why", p.why).put("tor", p.torrent).put("posted", p.postedAt));
                }
                all.put(entry.getKey(), a);
            }
            SharedPreferences.Editor e = cache.edit().putString("lists", all.toString()).putInt("period", period)
                    .putString("language", fetchedLanguage)
                    .putLong("keyStamp", keyStamp).putInt("version", CACHE_VERSION);
            for (Map.Entry<String, Long> entry : listAts.entrySet()) e.putLong("listAt:" + entry.getKey(), entry.getValue());
            // Watchmode links of titles no longer in the list go (the refused-key mark stays).
            Set<String> keep = new HashSet<>();
            // Every list's titles, the Favorites' and the feed's too: without theirs, each save took their links away and the next pass asked again.
            for (List<Pick> l : lists.values()) for (Pick p : l) {
                keep.add(scoreKey(p));
                for (String app : servicesOf(p)) keep.add(linkKey(p, app));
            }
            long day = System.currentTimeMillis() - 24 * 3_600_000L;
            for (Map.Entry<String, ?> old : cache.getAll().entrySet()) {   // JustWatch's "no" of a day ago: forgotten
                if (old.getKey().startsWith("jwn:") && old.getValue() instanceof Long && (Long) old.getValue() < day) e.remove(old.getKey());
            }
            for (String k : cache.getAll().keySet()) if ((k.startsWith("wm:") || k.startsWith("wm2:") || k.startsWith("lk:") || k.startsWith("sc:")) && !k.equals("wm:refused") && !keep.contains(k)) e.remove(k);
            e.apply();
        } catch (Exception ignored) {
        }
    }

    private static JSONArray alts(Pick p) {
        JSONArray a = new JSONArray();
        for (String[] alt : p.alts) a.put(new JSONArray().put(alt[0]).put(alt[1]));
        return a;
    }

    private static List<Pick> parse(JSONArray a) {
        List<Pick> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Pick p = new Pick();
            p.id = o.optInt("id");
            p.jellyfin = o.has("jf") ? o.optString("jf") : null;
            p.kind = o.optString("kind");
            p.title = o.optString("title");
            p.backdrop = o.optString("backdrop").isEmpty() ? null : o.optString("backdrop");   // "" would name the cache folder itself
            p.poster = o.optString("poster").isEmpty() ? null : o.optString("poster");
            p.art = o.optBoolean("art");
            p.logo = o.optString("logo").isEmpty() ? null : o.optString("logo");
            p.link = o.optString("link").isEmpty() ? null : o.optString("link");
            p.meta = o.optString("meta");
            p.app = o.optString("app").isEmpty() ? null : o.optString("app");
            p.pkg = o.optString("pkg").isEmpty() ? null : o.optString("pkg");
            p.detailed = o.optBoolean("detailed");
            p.lang = o.optString("lang");
            JSONArray fs = o.optJSONArray("features");
            for (int j = 0; fs != null && j < fs.length(); j++) p.features.add(fs.optString(j));
            p.firstGenre = o.optString("genre");
            p.leadActor = o.optString("actor");
            p.popularity = o.optDouble("pop", 0);
            p.setScore(o.optDouble("score", 0));
            p.trailer = o.optString("trailer").isEmpty() ? null : o.optString("trailer");
            p.imdbId = o.optString("imdb").isEmpty() ? null : o.optString("imdb");
            JSONArray alts = o.optJSONArray("alts");
            for (int j = 0; alts != null && j < alts.length(); j++) {
                JSONArray alt = alts.optJSONArray(j);
                if (alt != null && alt.length() == 2) p.alts.add(new String[] {alt.optString(0), alt.optString(1)});
            }
            p.releasedAt = o.optLong("released", 0);
            if (p.releasedAt > System.currentTimeMillis()) {   // saved before a title to come stopped taking a service
                p.app = p.pkg = p.link = null;
                p.alts.clear();
            }
            p.overview = o.optString("overview");
            p.director = o.optString("director");
            p.cast = o.optString("cast");
            p.genres = o.optString("genres");
            p.certification = o.optString("cert");
            p.year = o.optInt("year", 0);
            p.length = o.optString("length");
            p.window = o.optString("win");
            p.other = o.optBoolean("other");
            p.elsewhere = o.optString("where").isEmpty() ? null : o.optString("where");
            p.rentOn = o.optString("rent").isEmpty() ? null : o.optString("rent");
            p.inCinemas = o.optLong("cin", 0);
            p.streamingAt = o.optLong("dig", 0);
            p.src = o.optString("src");
            p.torrent = o.optString("tor");
            p.postedAt = o.optLong("posted", 0);
            p.why = p.reason = o.optString("why");
            String[] f = o.optString("ratings").split(",");
            if (f.length == 5) {
                try {
                    p.setRatings(Double.parseDouble(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]), f[3].equals("1"), Integer.parseInt(f[4]));
                } catch (NumberFormatException ignored) {
                }
            }
            out.add(p);
        }
        return out;
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
