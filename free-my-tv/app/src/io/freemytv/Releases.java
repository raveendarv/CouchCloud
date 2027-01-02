package io.freemytv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * Radarr's answers, read and sorted, and the bodies sent back. No android.* and no org.json (the JDK has no
 * org.json, and the tests run on the JDK): a small JSON reader of its own.
 */
final class Releases {
    private Releases() {}

    private static final String PROWLARR_SUFFIX = " (Prowlarr)";

    /** One release the indexers offered. Unknown numbers are -1. */
    static final class Row {
        String guid = "", title = "", size = "", indexer = "", protocol = "unknown", reason = "";
        int indexerId, seeders = -1, ageN;
        double hours = -1;   // its age; -1 unknown
        int order;   // its place in Radarr's own answer: Radarr lists what it would pick first
        long bytes;
        List<String> chips = new ArrayList<>();   // "1080p", "WEB-DL", "HEVC"…: what the name says, readable
        List<String> languages = new ArrayList<>();   // its language chips ("Multi" included)
        char ageUnit;
        boolean rejected;

        /** "1080p", "4K"… or "" when the name doesn't say. */
        String resolution() {
            return !chips.isEmpty() && isResolution(chips.get(0)) ? chips.get(0) : "";
        }

        /** A torrent with more than a handful of seeders that isn't a cinema recording. Radarr's rejections don't count. */
        boolean healthy() {
            return protocol.equals("torrent") && seeders > 10 && !chips.contains("CAM");
        }
    }

    /** Torrents by seeders, then torrents without a count, then the rest. */
    private static int group(Row r) {
        if (!r.protocol.equals("torrent")) return 2;
        return r.seeders >= 0 ? 0 : 1;
    }

    static List<Row> parse(String json, int max) {
        return parse(json, max, false);
    }

    /** `all`: also what Radarr wouldn't download (the feed: a film that isn't in its library). */
    static List<Row> parse(String json, int max, boolean all) {
        if (json == null) throw new IllegalArgumentException("no text");
        Reader reader = new Reader(json);
        reader.skipSpace();
        reader.expect('[');
        reader.skipSpace();
        List<Row> rows = new ArrayList<>();
        if (!reader.take(']')) do {
            Object o = reader.value(1, Fields.ROW);
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            String guid = str(m.get("guid"));
            if (guid == null || guid.isEmpty() || (!all && Boolean.FALSE.equals(m.get("downloadAllowed")))) continue;
            Row r = new Row();
            r.guid = guid;
            r.indexerId = (int) num(m.get("indexerId"), 0);
            r.title = orEmpty(str(m.get("title")));
            r.order = rows.size();
            r.chips = chips(r.title);
            addLanguages(r.chips, m.get("languages"));
            for (String chip : r.chips) if (chip.equals("Multi") || isLanguage(chip)) r.languages.add(chip);
            r.bytes = (long) num(m.get("size"), 0);
            r.size = size(r.bytes);
            r.indexer = orEmpty(str(m.get("indexer")));
            if (r.indexer.endsWith(PROWLARR_SUFFIX)) {
                r.indexer = r.indexer.substring(0, r.indexer.length() - PROWLARR_SUFFIX.length());
            }
            String protocol = str(m.get("protocol"));
            if (protocol != null) r.protocol = protocol;
            r.seeders = (int) num(m.get("seeders"), -1);
            r.rejected = Boolean.TRUE.equals(m.get("rejected"));
            Object why = m.get("rejections");
            if (why instanceof List) {
                for (Object w : (List<?>) why) {
                    String text = w instanceof Map ? first((Map<?, ?>) w, "reason", "message") : str(w);
                    if (text != null && !text.isEmpty()) {
                        r.reason = text;
                        break;
                    }
                }
            }
            double hours = num(m.get("ageHours"), -1);
            if (hours < 0) {
                double days = num(m.get("age"), -1);
                if (days >= 0) hours = days * 24;
            }
            r.hours = hours;
            if (hours >= 0) {
                if (hours < 48) {
                    r.ageN = Math.max(1, (int) hours);
                    r.ageUnit = 'h';
                } else if (hours < 365 * 24) {
                    r.ageN = (int) (hours / 24);
                    r.ageUnit = 'd';
                } else {
                    r.ageN = (int) (hours / 24 / 365);
                    r.ageUnit = 'y';
                }
            }
            rows.add(r);
        } while (reader.more(']'));
        reader.end();
        // Collections.sort is stable: ties keep Radarr's order.
        Collections.sort(rows, new Comparator<Row>() {
            @Override public int compare(Row a, Row b) {
                int g = group(a) - group(b);
                return g != 0 ? g : group(a) == 0 ? b.seeders - a.seeders : 0;
            }
        });
        return rows.size() > max ? new ArrayList<>(rows.subList(0, max)) : rows;
    }

    static final int BEST = 0, SEEDERS = 1, SMALLEST = 2, NEWEST = 3;

    /**
     * The rows to show: only the `resolutions`, the indexers whose name holds one of the `sites` and the `languages` (each
     * several, comma separated; "" = all), without cinema recordings when `noCam`, in the order asked.
     * "Multi" goes with every language, and a release that names none is in the film's `original`. BEST is best() first, then Radarr's own order with what it rejects last;
     * SEEDERS is the order parse() gave; SMALLEST puts unknown sizes last, NEWEST unknown ages.
     */
    static List<Row> view(List<Row> rows, String resolutions, String sites, String languages, String original, boolean noCam, int sort) {
        List<Row> out = new ArrayList<>();
        String res = "," + resolutions + ",";
        String[] s = sites.toLowerCase(Locale.ROOT).split(","), l = languages.split(",");
        for (Row r : rows) {
            if ((resolutions.isEmpty() || res.contains("," + r.resolution() + ",")) && !(noCam && r.chips.contains(CAM))
                    && holds(r.indexer.toLowerCase(Locale.ROOT), s) && speaks(r, l, original)) out.add(r);
        }
        if (sort == BEST) {
            final Row best = best(out);
            Collections.sort(out, new Comparator<Row>() {
                @Override public int compare(Row a, Row b) {
                    if (a == best || b == best) return a == best ? (b == best ? 0 : -1) : 1;
                    return a.rejected != b.rejected ? (a.rejected ? 1 : -1) : a.order - b.order;
                }
            });
        } else if (sort == NEWEST) {
            Collections.sort(out, new Comparator<Row>() {
                @Override public int compare(Row a, Row b) {
                    return Double.compare(a.hours >= 0 ? a.hours : Double.MAX_VALUE, b.hours >= 0 ? b.hours : Double.MAX_VALUE);
                }
            });
        } else if (sort == SMALLEST) {
            Collections.sort(out, new Comparator<Row>() {
                @Override public int compare(Row a, Row b) {
                    return Long.compare(a.bytes > 0 ? a.bytes : Long.MAX_VALUE, b.bytes > 0 ? b.bytes : Long.MAX_VALUE);
                }
            });
        }
        return out;
    }

    private static boolean holds(String name, String[] parts) {
        for (String part : parts) if (name.contains(part)) return true;   // "": every site
        return false;
    }

    private static boolean speaks(Row r, String[] languages, String original) {
        if (r.languages.contains("Multi")) return true;
        for (String l : languages) if (l.isEmpty() || r.languages.contains(l) || (r.languages.isEmpty() && l.equals(original))) return true;
        return false;
    }

    /**
     * What a film's list has to choose from: its resolutions ('r', the sharpest first), its sites ('s') or its languages
     * ('l': the most offered first, "Multi" last; a release that names none counts for the film's `original`).
     */
    static List<String> offered(List<Row> rows, char what, String original) {
        List<String> out = new ArrayList<>();
        final Map<String, Integer> n = new LinkedHashMap<>();
        for (Row r : rows) {
            List<String> values = what == 'r' ? Collections.singletonList(r.resolution()) : what == 's' ? Collections.singletonList(r.indexer)
                    : r.languages.isEmpty() ? Collections.singletonList(original) : r.languages;
            for (String v : values) {
                if (v.isEmpty() || v.contains(",")) continue;   // a comma would split a saved choice
                Integer had = n.get(v);
                n.put(v, had == null ? 1 : had + 1);
            }
        }
        out.addAll(n.keySet());
        if (what != 's') Collections.sort(out, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                if (what == 'r') return resolutionRank(a) - resolutionRank(b);
                boolean ma = a.equals("Multi"), mb = b.equals("Multi");
                return ma != mb ? (ma ? 1 : -1) : n.get(b) - n.get(a);
            }
        });
        return out;
    }

    /** Of the `wished` (comma separated), those this list `offered`. */
    static String live(String wished, List<String> offered) {
        List<String> out = new ArrayList<>();
        for (String w : wished.split(",")) if (offered.contains(w)) out.add(w);
        return String.join(",", out);
    }

    /** The one to suggest: the healthy one with the most seeders, the newest of a tie; or null. */
    static Row best(List<Row> rows) {
        Row best = null;
        for (Row r : rows) {
            if (!r.healthy()) continue;
            if (best == null || r.seeders > best.seeders
                    || (r.seeders == best.seeders && r.hours >= 0 && (best.hours < 0 || r.hours < best.hours))) best = r;
        }
        return best;
    }

    /** One film in an indexer's feed: its posts (one per language and copy) read together. */
    static final class Post {
        String name = "", source = "", imdb = "";   // source: its best copy ("WEB-DL", "CAM"), "" when no name says; imdb: YTS says it
        int year;
        double hours = -1;   // since its newest post; -1 unknown
        List<String> languages = new ArrayList<>(), resolutions = new ArrayList<>();
    }

    /** The films in the feeds of the indexers named like `site`, newest first. A release named without "(year)" is left out. */
    static List<Post> latest(List<Row> rows, String site) {
        Map<String, Post> films = new LinkedHashMap<>();
        String s = site.toLowerCase(Locale.ROOT);
        for (Row r : rows) {
            if (!r.indexer.toLowerCase(Locale.ROOT).contains(s)) continue;
            int open = -1, year = 0;   // "Name (2026) Tamil HQ PreDVD - 1080p…"
            while (year == 0 && (open = r.title.indexOf(" (", open + 1)) > 0) {
                if (r.title.length() <= open + 6 || r.title.charAt(open + 6) != ')') continue;
                try {
                    year = Integer.parseInt(r.title.substring(open + 2, open + 6));
                } catch (NumberFormatException notAYear) {
                }
            }
            if (year == 0) continue;
            String name = r.title.substring(0, open).trim(), key = name.toLowerCase(Locale.ROOT) + year;
            Post p = films.get(key);
            if (p == null) {
                p = new Post();
                p.name = name;
                p.year = year;
                films.put(key, p);
            }
            if (r.hours >= 0 && (p.hours < 0 || r.hours < p.hours)) p.hours = r.hours;
            copies(p, r.chips);
            for (String l : r.languages) if (!l.equals("Multi") && !p.languages.contains(l)) p.languages.add(l);
        }
        List<Post> out = new ArrayList<>(films.values());
        Collections.sort(out, new Comparator<Post>() {   // stable: the feed's order on a tie
            @Override public int compare(Post a, Post b) {
                return Double.compare(a.hours >= 0 ? a.hours : Double.MAX_VALUE, b.hours >= 0 ? b.hours : Double.MAX_VALUE);
            }
        });
        return out;
    }

    /** One more copy of a film: its size joins the film's (biggest first), and its source is the film's when it is the better one. */
    private static void copies(Post p, List<String> chips) {
        for (String chip : chips) {
            if (isResolution(chip) && !p.resolutions.contains(chip)) p.resolutions.add(chip);
            if (sourceRank(chip) < sourceRank(p.source)) p.source = chip;
        }
        Collections.sort(p.resolutions, new Comparator<String>() {
            @Override public int compare(String a, String b) { return resolutionRank(a) - resolutionRank(b); }
        });
    }

    /**
     * A page of YTS's own list (list_movies.json, newest first), in its order: each film with its IMDb id, its copies
     * read together and the hours since it was added (`now` in ms). A page past the last is empty; a film without an
     * IMDb id is left out. Text that isn't YTS's answer: IllegalArgumentException.
     */
    static List<Post> yts(String json, long now) {
        Object root = json(json), data = root instanceof Map ? ((Map<?, ?>) root).get("data") : null;
        if (!(data instanceof Map)) throw new IllegalArgumentException("no data");
        List<Post> out = new ArrayList<>();
        Object movies = ((Map<?, ?>) data).get("movies");
        if (movies instanceof List) for (Object o : (List<?>) movies) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Post p = new Post();
            p.imdb = orEmpty(str(m.get("imdb_code")));
            if (!p.imdb.matches("tt[0-9]+")) continue;   // it goes into TMDB's address as it is
            p.name = orEmpty(str(m.get("title")));
            p.year = (int) num(m.get("year"), 0);
            String language = orEmpty(str(m.get("language")));   // its code here ("ta"), where a feed's posts have names
            if (!language.isEmpty()) p.languages.add(language);
            double at = num(m.get("date_uploaded_unix"), 0);
            if (at > 0) p.hours = Math.max(0, (now / 1000.0 - at) / 3600);
            Object torrents = m.get("torrents");
            if (torrents instanceof List) for (Object t : (List<?>) torrents) {   // {"quality":"2160p","type":"web"}
                if (t instanceof Map) copies(p, chips(orEmpty(str(((Map<?, ?>) t).get("quality"))) + " " + orEmpty(str(((Map<?, ?>) t).get("type")))));
            }
            out.add(p);
        }
        return out;
    }

    /**
     * What list_movies.json is asked: the films as YTS added them, or (`popular`) the most downloaded of one year. YTS
     * takes a year only as a search word, and a year's first weeks have no downloads yet: through February it is the last.
     * `size`: only its films with a copy that size (one of YTS_SIZES; 4K is one in 50 of what it adds), "" for all.
     */
    static String ytsQuery(boolean popular, String size, long now) {
        String quality = size.isEmpty() ? "" : "&quality=" + (size.equals(UHD) ? "2160p" : size);
        if (!popular) return "sort_by=date_added" + quality;
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(now);
        c.add(java.util.Calendar.MONTH, -2);
        return "sort_by=download_count&query_term=" + c.get(java.util.Calendar.YEAR) + quality;
    }

    /** Trending: of YTS's most downloaded, only the films it added in the last 30 days (one without a date is left out). */
    static void ytsTrending(List<Post> films) {
        films.removeIf(f -> f.hours < 0 || f.hours > 30 * 24);
    }

    static final String CAM = "CAM", HD = "HD", BLURAY = "BluRay";
    static final String UHD = "4K";   // RESOLUTION's chip: the quality filter offers it beside the three grades
    static final String[] YTS_SIZES = {"720p", "1080p", UHD};   // the YTS list's quality filter

    /**
     * A copy's source in three grades: CAM (filmed in a cinema), BluRay (from the disc, a Remux too), HD (everything
     * between: WEB-DL is the streaming service's own file, HDRip and WEBRip a smaller encode of it). "" stays "".
     */
    static String grade(String source) {
        return source.isEmpty() ? "" : source.equals(CAM) ? CAM : source.equals(BLURAY) || source.equals("Remux") ? BLURAY : HD;
    }

    /** SOURCE lists the best copy first; a chip that is no source comes after them all. */
    private static int sourceRank(String chip) {
        for (int i = 0; i < SOURCE.length; i++) if (SOURCE[i][0].equals(chip)) return i;
        return SOURCE.length;
    }

    private static int resolutionRank(String chip) {
        for (int i = 0; i < RESOLUTION.length; i++) if (RESOLUTION[i][0].equals(chip)) return i;
        return RESOLUTION.length;
    }

    /** Not one of the name's other chips: a language, whether from the name or from Radarr. */
    private static boolean isLanguage(String chip) {
        for (String[][] table : new String[][][] {RESOLUTION, SOURCE, VISION, HDR, CODEC}) {
            for (String[] row : table) if (row[0].equals(chip)) return false;
        }
        for (String[] row : AUDIO) if (chip.startsWith(row[0])) return false;
        return !chip.equals("5.1") && !chip.equals("7.1");
    }

    private static boolean isResolution(String chip) {
        for (String[] row : RESOLUTION) if (row[0].equals(chip)) return true;
        return false;
    }

    // Each row: the chip, then the words that mean it (whole words, lower case, punctuation read as spaces).
    private static final String[][] RESOLUTION = {{"4K", "2160p", "4k", "uhd"}, {"1080p", "1080p", "1080i"}, {"720p", "720p"}, {"480p", "480p", "576p"}};
    private static final String[][] SOURCE = {{"Remux", "remux"}, {"BluRay", "bluray", "blu ray", "bdrip", "brrip"}, {"WEBRip", "webrip", "web rip"},
        {"WEB-DL", "web dl", "webdl", "web"}, {"HDRip", "hdrip", "hd rip"}, {"HDTV", "hdtv"}, {"DVD", "dvdrip", "dvd"},
        {"CAM", "hdcam", "hdcamrip", "camrip", "cam", "hdts", "telesync", "hdtc", "predvd", "pre dvd"}};
    private static final String[][] VISION = {{"Dolby Vision", "dv", "dovi", "dolby vision"}};
    private static final String[][] HDR = {{"HDR", "hdr", "hdr10", "hdr10plus"}};
    private static final String[][] CODEC = {{"HEVC", "x265", "h265", "h 265", "hevc"}, {"H.264", "x264", "h264", "h 264", "avc"}, {"AV1", "av1"}, {"XviD", "xvid", "divx"}};
    private static final String[][] AUDIO = {{"Atmos", "atmos"}, {"TrueHD", "truehd"}, {"DTS-HD", "dts hd", "dtshd"}, {"DTS", "dts"},
        {"DD+", "ddp", "ddp5", "ddp7", "ddp2", "eac3", "e ac3", "dd+"}, {"DD", "dd", "dd5", "ac3"}, {"AAC", "aac", "aac5", "aac2"}};
    private static final String[][] LANGUAGE = {{"Tamil", "tamil", "tam"}, {"Telugu", "telugu"}, {"Hindi", "hindi", "hin"}, {"Malayalam", "malayalam"},
        {"Kannada", "kannada"}, {"English", "english", "eng"}};

    private static String pick(String name, String[][] table) {
        for (String[] row : table) {
            for (int i = 1; i < row.length; i++) if (name.contains(" " + row[i] + " ")) return row[0];
        }
        return null;
    }

    /**
     * A release name as chips, most telling first: resolution, source, HDR, codec, sound, language. Plain word
     * matching, no regular expressions (Android's differ from the JDK's). Nothing recognised: an empty list.
     */
    static List<String> chips(String title) {
        StringBuilder b = new StringBuilder(" ");
        String lower = title == null ? "" : title.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean word = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '+';
            if (word) b.append(c);
            else if (b.charAt(b.length() - 1) != ' ') b.append(' ');
        }
        if (b.charAt(b.length() - 1) != ' ') b.append(' ');
        String name = b.toString();
        List<String> out = new ArrayList<>();
        for (String[][] table : new String[][][] {RESOLUTION, SOURCE, VISION, HDR, CODEC}) {
            String chip = pick(name, table);
            if (chip != null) out.add(chip);
        }
        String audio = pick(name, AUDIO), channels = name.contains("7 1 ") ? "7.1" : name.contains("5 1 ") ? "5.1" : null;
        if (audio != null || channels != null) out.add(audio == null ? channels : channels == null ? audio : audio + " " + channels);
        List<String> languages = new ArrayList<>();
        for (String[] row : LANGUAGE) {
            if (pick(name, new String[][] {row}) != null) languages.add(row[0]);
        }
        if (languages.size() > 2 || (languages.isEmpty() && (name.contains(" multi ") || name.contains(" dual ")))) out.add("Multi");
        else out.addAll(languages);
        return out;
    }

    /** The name doesn't say its language: Radarr's own reading of the release (its "languages"), three or more as "Multi". */
    private static void addLanguages(List<String> chips, Object languages) {
        if (!(languages instanceof List) || chips.contains("Multi")) return;
        for (String[] row : LANGUAGE) if (chips.contains(row[0])) return;
        List<String> names = new ArrayList<>();
        for (Object o : (List<?>) languages) {
            String name = o instanceof Map ? str(((Map<?, ?>) o).get("name")) : null;
            if (name != null && !name.isEmpty() && !name.equals("Unknown") && !names.contains(name)) names.add(name);
        }
        if (names.size() > 2) chips.add("Multi");
        else chips.addAll(names);
    }

    /** 1024-based, a dot whatever the locale; "" when unknown. */
    static String size(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1L << 30) return String.format(Locale.ROOT, "%.1f GB", bytes / (double) (1L << 30));
        return Math.max(1, Math.round(bytes / (double) (1L << 20))) + " MB";
    }

    /** {id, hasFile ? 1 : 0} of the movie Radarr has, or null for []. */
    static int[] movie(String json) {
        Map<?, ?> m = firstObject(json);
        if (m == null) return null;
        return new int[] {(int) num(m.get("id"), -1), Boolean.TRUE.equals(m.get("hasFile")) ? 1 : 0};
    }

    /** Radarr's GET /api/v3/history/movie (imports): whether one of them is the download `hash` (any case). */
    static boolean imported(String json, String hash) {
        Object root = read(json);
        if (!(root instanceof List)) throw new IllegalArgumentException("not a list");
        for (Object o : (List<?>) root) {
            if (o instanceof Map && hash.equalsIgnoreCase(str(((Map<?, ?>) o).get("downloadId")))) return true;
        }
        return false;
    }

    /** The id of the movie Radarr just added. */
    static int addedId(String json) {
        Object root = read(json);
        if (!(root instanceof Map)) throw new IllegalArgumentException("not an object");
        int id = (int) num(((Map<?, ?>) root).get("id"), -1);
        if (id < 0) throw new IllegalArgumentException("no id");
        return id;
    }

    static String firstPath(String json) {
        Map<?, ?> m = firstObject(json);
        return m == null ? null : str(m.get("path"));
    }

    /** Prowlarr's list of indexers: the id of the one named like `site` (lower case), or -1. */
    static int indexerId(String json, String site) {
        Object root = read(json);
        if (root instanceof List) for (Object o : (List<?>) root) {
            String name = o instanceof Map ? str(((Map<?, ?>) o).get("name")) : null;
            if (name != null && name.toLowerCase(Locale.ROOT).contains(site)) return (int) num(((Map<?, ?>) o).get("id"), -1);
        }
        return -1;
    }

    static int firstId(String json) {
        Map<?, ?> m = firstObject(json);
        return m == null ? -1 : (int) num(m.get("id"), -1);
    }

    /** Radarr's own message from an error body, or null. */
    static String error(String body) {
        if (body == null) return null;
        try {
            Object root = read(body);
            if (root instanceof List && !((List<?>) root).isEmpty()) root = ((List<?>) root).get(0);
            String text = root instanceof Map ? first((Map<?, ?>) root, "message", "errorMessage") : null;
            return text == null || text.isEmpty() ? null : text;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The Id of the item of Jellyfin's {"Items":[…]} for this movie, or null: its ProviderIds.Tmdb, else its Imdb (Jellyfin
     * often has only that one), else the one item named exactly `title`.
     */
    static String jellyfinId(String json, int tmdbId, String imdbId, String title) {
        Object root = read(json);
        Object items = root instanceof Map ? ((Map<?, ?>) root).get("Items") : null;
        if (!(items instanceof List)) throw new IllegalArgumentException("no Items");
        String byImdb = null, byName = null;
        int named = 0;
        for (Object o : (List<?>) items) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            String id = str(m.get("Id"));
            if (id == null || id.isEmpty()) continue;
            Object ids = m.get("ProviderIds");
            if (ids instanceof Map) {
                if (String.valueOf(tmdbId).equals(str(((Map<?, ?>) ids).get("Tmdb")))) return id;
                if (byImdb == null && imdbId != null && imdbId.equalsIgnoreCase(str(((Map<?, ?>) ids).get("Imdb")))) byImdb = id;
            }
            if (title != null && title.equalsIgnoreCase(str(m.get("Name")))) {
                named++;
                byName = id;
            }
        }
        return byImdb != null ? byImdb : named == 1 ? byName : null;
    }

    static String addMovieBody(String title, int year, int tmdbId, int qualityProfileId, String rootFolderPath) {
        return "{\"title\":" + quote(title) + ",\"year\":" + year + ",\"tmdbId\":" + tmdbId + ",\"titleSlug\":\"" + tmdbId
            + "\",\"qualityProfileId\":" + qualityProfileId + ",\"rootFolderPath\":" + quote(rootFolderPath)
            + ",\"monitored\":false,\"minimumAvailability\":\"released\",\"addOptions\":{\"searchForMovie\":false}}";
    }

    static String grabBody(String guid, int indexerId) {
        return "{\"guid\":" + quote(guid) + ",\"indexerId\":" + indexerId + "}";
    }

    // --- the reader

    private static Map<?, ?> firstObject(String json) {
        Object root = read(json);
        if (!(root instanceof List)) throw new IllegalArgumentException("not an array");
        List<?> list = (List<?>) root;
        if (list.isEmpty()) return null;
        if (!(list.get(0) instanceof Map)) throw new IllegalArgumentException("not an object");
        return (Map<?, ?>) list.get(0);
    }

    /** Any JSON text as LinkedHashMap, ArrayList, String, Double, Boolean or null; bad text: IllegalArgumentException. */
    static Object json(String text) {
        return read(text);
    }

    private static String str(Object o) {
        return o instanceof String ? (String) o : null;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static double num(Object o, double none) {
        return o instanceof Double ? (Double) o : none;
    }

    private static String first(Map<?, ?> m, String a, String b) {
        String s = str(m.get(a));
        return s != null && !s.isEmpty() ? s : str(m.get(b));
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    private static Object read(String text) {
        if (text == null) throw new IllegalArgumentException("no text");
        Reader r = new Reader(text);
        Object v = r.value(0, Fields.ALL);
        r.end();
        return v;
    }

    // Keep only the fields the release row needs; other endpoint parsers still use ALL.
    private enum Fields {
        ALL, SKIP, SCALAR, ROW, REJECTIONS, REASON;

        Fields field(String name) {
            switch (this) {
                case ALL: return ALL;
                case ROW:
                    switch (name) {
                        case "guid": case "indexerId": case "title": case "size": case "indexer":
                        case "protocol": case "seeders": case "rejected":
                        case "downloadAllowed": case "ageHours": case "age": return SCALAR;
                        case "rejections": case "languages": return REJECTIONS;   // lists of small objects: REASON keeps their text
                        default: return SKIP;
                    }
                case REASON: return name.equals("reason") || name.equals("message") || name.equals("name") ? SCALAR : SKIP;
                default: return SKIP;
            }
        }
    }

    /** Objects become LinkedHashMap, arrays ArrayList, numbers Double. Bad text: IllegalArgumentException. */
    private static final class Reader {
        // A hostile 8 MB of "[" must not overflow the stack.
        private static final int MAX_DEPTH = 64;
        private final String s;
        int i;

        Reader(String s) {
            this.s = s;
        }

        void skipSpace() {
            while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) i++;
        }

        private IllegalArgumentException bad(String why) {
            return new IllegalArgumentException(why + " at " + i);
        }

        private char next() {
            if (i >= s.length()) throw bad("cut off");
            return s.charAt(i);
        }

        private void expect(char c) {
            if (next() != c) throw bad("expected " + c);
            i++;
        }

        private boolean take(char c) {
            if (i == s.length() || s.charAt(i) != c) return false;
            i++;
            return true;
        }

        private boolean more(char end) {
            skipSpace();
            if (take(end)) return false;
            expect(',');
            return true;
        }

        private void end() {
            skipSpace();
            if (i != s.length()) throw bad("text after the value");
        }

        Object value(int depth, Fields fields) {
            if (depth > MAX_DEPTH) throw bad("too deep");
            skipSpace();
            char c = next();
            if (c == '{') return object(depth, fields == Fields.SCALAR || fields == Fields.REJECTIONS ? Fields.SKIP : fields);
            if (c == '[') return array(depth, fields);
            boolean keep = fields == Fields.ALL || fields == Fields.SCALAR || fields == Fields.REASON;
            if (c == '"') return string(keep);
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            return number(keep);
        }

        private Object object(int depth, Fields fields) {
            Map<String, Object> m = fields == Fields.SKIP ? null : new LinkedHashMap<>();
            expect('{');
            skipSpace();
            if (take('}')) return m;
            do {
                skipSpace();
                String name = string(m != null);
                skipSpace();
                expect(':');
                Fields field = m == null ? Fields.SKIP : fields.field(name);
                Object v = value(depth + 1, field);
                if (field != Fields.SKIP) m.put(name, v);
            } while (more('}'));
            return m;
        }

        private Object array(int depth, Fields fields) {
            Fields item = fields == Fields.ALL ? Fields.ALL : fields == Fields.REJECTIONS ? Fields.REASON : Fields.SKIP;
            List<Object> a = item == Fields.SKIP ? null : new ArrayList<>();
            expect('[');
            skipSpace();
            if (take(']')) return a;
            do {
                Object v = value(depth + 1, item);
                if (a != null) a.add(v);
            } while (more(']'));
            return a;
        }

        private String string(boolean keep) {
            expect('"');
            StringBuilder b = keep ? new StringBuilder() : null;
            while (true) {
                char c = next();
                i++;
                if (c == '"') return b == null ? null : b.toString();
                if (c < 0x20) throw bad("control character in string");
                if (c == '\\') {
                    c = next();
                    i++;
                    switch (c) {
                        case '"': case '\\': case '/': break;
                        case 'b': c = '\b'; break;
                        case 'f': c = '\f'; break;
                        case 'n': c = '\n'; break;
                        case 'r': c = '\r'; break;
                        case 't': c = '\t'; break;
                        case 'u':
                            int code = 0;
                            for (int j = 0; j < 4; j++) {
                                char hex = next();
                                int digit = hex < 128 ? Character.digit(hex, 16) : -1;
                                if (digit < 0) throw bad("bad \\u escape");
                                code = (code << 4) | digit;
                                i++;
                            }
                            c = (char) code;
                            break;
                        default: throw bad("bad escape");
                    }
                }
                if (b != null) b.append(c);
            }
        }

        private void digits() {
            int start = i;
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            if (i == start) throw bad("expected a digit");
        }

        private Object number(boolean keep) {
            int start = i;
            take('-');
            if (!take('0')) digits();
            if (take('.')) digits();
            if (take('e') || take('E')) {
                if (!take('+')) take('-');
                digits();
            }
            return keep ? Double.valueOf(s.substring(start, i)) : null;
        }
    }
}
