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
        String guid = "", title = "", size = "", quality = "", indexer = "", protocol = "unknown", reason = "";
        int indexerId, seeders = -1, leechers = -1, ageN;
        int order;   // its place in Radarr's own answer: Radarr lists what it would pick first
        long bytes;
        List<String> chips = new ArrayList<>();   // "1080p", "WEB-DL", "HEVC"…: what the name says, readable
        char ageUnit;
        boolean rejected;

        /** "1080p", "4K"… or "" when the name doesn't say. */
        String resolution() {
            return !chips.isEmpty() && isResolution(chips.get(0)) ? chips.get(0) : "";
        }

        /** Radarr would take it, and a torrent has more than a handful of seeders. */
        boolean healthy() {
            return !rejected && (!protocol.equals("torrent") || seeders > 10);
        }

        /** "4.2 GB · WEBDL-1080p · 1337x": the parts that are known. */
        String facts() {
            StringBuilder s = new StringBuilder();
            for (String part : new String[] {size, quality, indexer}) {
                if (part.isEmpty()) continue;
                if (s.length() > 0) s.append(" · ");
                s.append(part);
            }
            return s.toString();
        }
    }

    /** Torrents by seeders, then torrents without a count, then the rest. */
    private static int group(Row r) {
        if (!r.protocol.equals("torrent")) return 2;
        return r.seeders >= 0 ? 0 : 1;
    }

    static List<Row> parse(String json, int max) {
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
            if (guid == null || guid.isEmpty() || Boolean.FALSE.equals(m.get("downloadAllowed"))) continue;
            Row r = new Row();
            r.guid = guid;
            r.indexerId = (int) num(m.get("indexerId"), 0);
            r.title = orEmpty(str(m.get("title")));
            r.order = rows.size();
            r.chips = chips(r.title);
            r.bytes = (long) num(m.get("size"), 0);
            r.size = size(r.bytes);
            r.indexer = orEmpty(str(m.get("indexer")));
            if (r.indexer.endsWith(PROWLARR_SUFFIX)) {
                r.indexer = r.indexer.substring(0, r.indexer.length() - PROWLARR_SUFFIX.length());
            }
            String protocol = str(m.get("protocol"));
            if (protocol != null) r.protocol = protocol;
            r.seeders = (int) num(m.get("seeders"), -1);
            r.leechers = (int) num(m.get("leechers"), -1);
            Object quality = m.get("quality");
            if (quality instanceof Map) {
                Object inner = ((Map<?, ?>) quality).get("quality");
                if (inner instanceof Map) r.quality = orEmpty(str(((Map<?, ?>) inner).get("name")));
            }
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

    static final int BEST = 0, SEEDERS = 1, SMALLEST = 2;

    /**
     * The rows to show: only `resolution` ("" = all), in the order asked. BEST is Radarr's own order with what it
     * rejects last; SEEDERS is the order parse() gave; SMALLEST puts unknown sizes last.
     */
    static List<Row> view(List<Row> rows, String resolution, int sort) {
        List<Row> out = new ArrayList<>();
        for (Row r : rows) if (resolution.isEmpty() || r.resolution().equals(resolution)) out.add(r);
        if (sort == BEST) {
            Collections.sort(out, new Comparator<Row>() {
                @Override public int compare(Row a, Row b) {
                    return a.rejected != b.rejected ? (a.rejected ? 1 : -1) : a.order - b.order;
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

    /** The one to suggest: the first that Radarr would take and that is well seeded, in Radarr's order; or null. */
    static Row best(List<Row> rows) {
        Row best = null;
        for (Row r : rows) if (r.healthy() && (best == null || r.order < best.order)) best = r;
        return best;
    }

    private static boolean isResolution(String chip) {
        for (String[] row : RESOLUTION) if (row[0].equals(chip)) return true;
        return false;
    }

    // Each row: the chip, then the words that mean it (whole words, lower case, punctuation read as spaces).
    private static final String[][] RESOLUTION = {{"4K", "2160p", "4k", "uhd"}, {"1080p", "1080p", "1080i"}, {"720p", "720p"}, {"480p", "480p", "576p"}};
    private static final String[][] SOURCE = {{"Remux", "remux"}, {"BluRay", "bluray", "blu ray", "bdrip", "brrip"}, {"WEBRip", "webrip", "web rip"},
        {"WEB-DL", "web dl", "webdl", "web"}, {"HDTV", "hdtv"}, {"DVD", "dvdrip", "dvd"},
        {"CAM", "hdcam", "camrip", "cam", "hdts", "telesync", "hdtc", "predvd", "pre dvd"}};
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

    /** The Id of the item of Jellyfin's {"Items":[…]} whose ProviderIds.Tmdb is `tmdbId`, or null. */
    static String jellyfinId(String json, int tmdbId) {
        Object root = read(json);
        Object items = root instanceof Map ? ((Map<?, ?>) root).get("Items") : null;
        if (!(items instanceof List)) throw new IllegalArgumentException("no Items");
        for (Object o : (List<?>) items) {
            if (!(o instanceof Map)) continue;
            Object ids = ((Map<?, ?>) o).get("ProviderIds");
            String id = str(((Map<?, ?>) o).get("Id"));
            if (id != null && !id.isEmpty() && ids instanceof Map && String.valueOf(tmdbId).equals(str(((Map<?, ?>) ids).get("Tmdb")))) return id;
        }
        return null;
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
        ALL, SKIP, SCALAR, ROW, QUALITY, QUALITY_NAME, REJECTIONS, REASON;

        Fields field(String name) {
            switch (this) {
                case ALL: return ALL;
                case ROW:
                    switch (name) {
                        case "guid": case "indexerId": case "title": case "size": case "indexer":
                        case "protocol": case "seeders": case "leechers": case "rejected":
                        case "downloadAllowed": case "ageHours": case "age": return SCALAR;
                        case "quality": return QUALITY;
                        case "rejections": return REJECTIONS;
                        default: return SKIP;
                    }
                case QUALITY: return name.equals("quality") ? QUALITY_NAME : SKIP;
                case QUALITY_NAME: return name.equals("name") ? SCALAR : SKIP;
                case REASON: return name.equals("reason") || name.equals("message") ? SCALAR : SKIP;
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
