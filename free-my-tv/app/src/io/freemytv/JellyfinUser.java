package io.freemytv;

/** Whether somebody signed in to their Jellyfin here (Services): what is asked and shown is that one's, nobody else's. */
final class JellyfinUser {
    private JellyfinUser() {}

    static boolean on() {
        return !Keys.jellyfinUrl().isEmpty() && !Keys.jellyfin().isEmpty() && !Keys.jellyfinUser().isEmpty();
    }

    /** Names this server and user, to tell what was saved from another one; 0 when nobody is signed in. */
    static int source() {
        return on() ? (Keys.jellyfinUrl() + "|" + Keys.jellyfinUser()).hashCode() | 1 : 0;
    }
}
