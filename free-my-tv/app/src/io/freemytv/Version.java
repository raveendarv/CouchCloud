package io.freemytv;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Is a release's tag ("v1.10") newer than the installed version ("1.9")? Plain Java (tools/test.sh). */
final class Version {
    private static final Pattern FORM = Pattern.compile("[vV]?(\\d{1,9}(?:\\.\\d{1,9}){0,3})(-[0-9A-Za-z.-]+)?(?:\\+.*)?");

    private Version() {}

    /** False for anything that doesn't read as a version: better no notice than a wrong one. */
    static boolean newer(String tag, String installed) {
        Matcher a = FORM.matcher(tag.trim()), b = FORM.matcher(installed.trim());
        if (!a.matches() || !b.matches()) return false;
        String[] x = a.group(1).split("\\."), y = b.group(1).split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int d = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (d != 0) return d > 0;
        }
        return a.group(2) == null && b.group(2) != null;   // 1.2 over 1.2-beta
    }

    /** "v1.2" → "1.2", as the app says its own. */
    static String plain(String tag) {
        return tag.trim().replaceFirst("^[vV]", "");
    }
}
