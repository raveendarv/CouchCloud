package io.freemytv;

import java.nio.charset.StandardCharsets;

public final class ProfileProcessTest {
    public static void main(String[] args) {
        String app = "io.freemytv";
        check(ProfileProcess.isHome(app, app + ":home"), "home can build");
        check(!ProfileProcess.isHome(app, app), "main/screensaver cannot build");
        check(!ProfileProcess.isHome(app, app + ":keys"), "keys cannot build");
        check(!ProfileProcess.isHome(app, "another.app:home"), "other home process cannot build");
        check(!ProfileProcess.isHome(app, null), "unknown process cannot build");
        check(ProfileProcess.isHome(app, ProfileProcess.nameFromCmdline((app + ":home\0extra\0").getBytes(StandardCharsets.UTF_8))),
                "API 26/27 uses argv[0] only");
        System.out.println("ProfileProcessTest: ok");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
