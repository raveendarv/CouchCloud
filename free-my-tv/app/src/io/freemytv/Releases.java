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

    /** One release the indexers offered. Unknown numbers are -1. */
    static final class Row {
        String guid = "", title = "", size = "", quality = "", indexer = "", protocol = "unknown", reason = "";
        int indexerId, seeders = -1, leechers = -1, ageN;
        char ageUnit;
        boolean rejected;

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
        Object root = read(json);
        if (!(root instanceof List)) throw new IllegalArgumentException("not an array");
        List<Row> rows = new ArrayList<>();
        for (Object o : (List<?>) root) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            String guid = str(m.get("guid"));
            if (guid == null || guid.isEmpty() || Boolean.FALSE.equals(m.get("downloadAllowed"))) continue;
            Row r = new Row();
            r.guid = guid;
            r.indexerId = (int) num(m.get("indexerId"), 0);
            r.title = orEmpty(str(m.get("title")));
            r.size = size((long) num(m.get("size"), 0));
            r.indexer = orEmpty(str(m.get("indexer")));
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
        }
        // Collections.sort is stable: ties keep Radarr's order.
        Collections.sort(rows, new Comparator<Row>() {
            @Override public int compare(Row a, Row b) {
                int g = group(a) - group(b);
                return g != 0 ? g : group(a) == 0 ? b.seeders - a.seeders : 0;
            }
        });
        return rows.size() > max ? new ArrayList<>(rows.subList(0, max)) : rows;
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
        Object v = r.value(0);
        r.skipSpace();
        if (r.i != text.length()) throw new IllegalArgumentException("text after the value");
        return v;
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

        Object value(int depth) {
            if (depth > MAX_DEPTH) throw bad("too deep");
            skipSpace();
            char c = next();
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            return number();
        }

        private Object object(int depth) {
            Map<String, Object> m = new LinkedHashMap<>();
            expect('{');
            skipSpace();
            if (next() == '}') { i++; return m; }
            while (true) {
                skipSpace();
                if (next() != '"') throw bad("expected a name");
                String name = string();
                skipSpace();
                expect(':');
                m.put(name, value(depth + 1));
                skipSpace();
                char c = next();
                i++;
                if (c == '}') return m;
                if (c != ',') throw bad("expected , or }");
            }
        }

        private Object array(int depth) {
            List<Object> a = new ArrayList<>();
            expect('[');
            skipSpace();
            if (next() == ']') { i++; return a; }
            while (true) {
                a.add(value(depth + 1));
                skipSpace();
                char c = next();
                i++;
                if (c == ']') return a;
                if (c != ',') throw bad("expected , or ]");
            }
        }

        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = next();
                i++;
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                char e = next();
                i++;
                switch (e) {
                    case '"': case '\\': case '/': b.append(e); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw bad("cut off");
                        try {
                            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        } catch (NumberFormatException x) {
                            throw bad("bad \\u escape");
                        }
                        i += 4;
                        break;
                    default: throw bad("bad escape");
                }
            }
        }

        private Object number() {
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (i == start) throw bad("unexpected character");
            try {
                return Double.valueOf(s.substring(start, i));
            } catch (NumberFormatException x) {
                throw bad("bad number");
            }
        }
    }
}
