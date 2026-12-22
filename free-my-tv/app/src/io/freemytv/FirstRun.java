package io.freemytv;

/** Is this TV being set up for the first time? Plain Java (tools/test.sh); Prefs.setupPending asks and remembers. */
final class FirstRun {
    static final String OPEN = "open", DONE = "done";

    private FirstRun() {}

    /**
     * `saved`: what was decided the first time (null then). `settings`: something is in the settings file (the home
     * screen's first start writes there); `used`: a mode switch, keys, ratings or Continue Watching are on the TV;
     * `key`: a TMDB key, from the build or the TV. Any of them means the app was in use before this setup existed.
     */
    static boolean pending(String saved, boolean settings, boolean used, boolean key) {
        if (key || DONE.equals(saved)) return false;
        return OPEN.equals(saved) || (!settings && !used);
    }
}
