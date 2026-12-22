package io.freemytv;

import java.util.List;

/** Whether Jellyfin is connected, and whose list to ask it for: its only user, or the one picked in Home Settings. */
final class JellyfinUser {
    private static final long CHECK_MS = 10 * 60_000L;   // the users are asked again this often (one may be gone)
    private static String user;
    private static int userOf;
    private static long userAt;

    private JellyfinUser() {}

    static boolean on() {
        return !Keys.jellyfinUrl().isEmpty() && !Keys.jellyfin().isEmpty();
    }

    /** Names this server and choice of user, to tell what was saved from another one; 0 when not connected. */
    static int source() {
        return on() ? (Keys.jellyfinUrl() + "|" + Prefs.jellyfinUser()).hashCode() | 1 : 0;
    }

    /** Who may be picked on the TV: everyone, or only config.properties' jellyfin_user (the others' names never show). */
    static List<String[]> users() throws Jellyfin.Failure {
        List<String[]> all = Jellyfin.users(Keys.jellyfinUrl(), Keys.jellyfin());
        String only = Config.JELLYFIN_USER.trim();
        if (!only.isEmpty()) all.removeIf(u -> !u[1].equalsIgnoreCase(only));
        return all;
    }

    /** The user's id, or null: several, and none was picked. In the background only. */
    static synchronized String id() throws Jellyfin.Failure {
        int source = source();
        long now = android.os.SystemClock.elapsedRealtime();
        if (user != null && userOf == source && now - userAt < CHECK_MS) return user;
        if (!People.first() && Prefs.jellyfinUser().isEmpty()) return null;   // the only one is likely the first profile's: said in Home Settings, not guessed
        List<String[]> users = users();
        user = Jellyfin.user(users, Prefs.jellyfinUser());
        userOf = source;
        userAt = now;
        return user;
    }
}
