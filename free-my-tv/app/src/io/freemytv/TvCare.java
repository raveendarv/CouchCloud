package io.freemytv;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * The top buttons that look after the TV itself: "Free up memory" closes the apps left open behind the home screen,
 * and "Turn off" offers sleep (the remote's power key: TCL wakes from it in seconds), restart and shut down (both start
 * fresh with empty memory and swap, but take about a minute to settle). All go through the TV's own ADB, as the mode
 * switch does.
 */
final class TvCare {
    /** `kind`: HomeView.NOTE_DONE, NOTE_INFO or NOTE_ERROR (the notice's icon and color). */
    interface Done { void say(String text, int kind); }

    private static final ExecutorService io = Ui.background(1);
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean busy;

    private TvCare() {}

    /**
     * Closes every app you can open that isn't part of the TV: the ones you installed and the preinstalled ones the
     * store updates (YouTube, Netflix). Never the protected list, the live TV app, the keyboard, an accessibility
     * service or this app. Without ADB, Android is asked to drop what those apps keep cached.
     */
    static void clean(Context c, Done done) {
        if (busy) return;
        busy = true;
        Context app = c.getApplicationContext();
        io.execute(() -> {
            String said;
            int kind = HomeView.NOTE_ERROR;
            try {
                List<String> pkgs = closable(app);
                long before = available();
                boolean forced = true;
                try (Adb adb = Adb.connect(app, 10_000, null)) {
                    StringBuilder cmd = new StringBuilder("am kill-all");   // what Android only keeps cached, of any app
                    for (String pkg : pkgs) cmd.append("; am force-stop ").append(pkg);
                    adb.shell(cmd.toString());
                } catch (IOException e) {
                    forced = false;
                    AppLog.w("free up memory: " + e.getMessage());
                    ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                    for (String pkg : pkgs) am.killBackgroundProcesses(pkg);
                }
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                long freed = Math.max(0, (available() - before) / 1024);
                AppLog.w("free up memory: " + pkgs.size() + " apps " + (forced ? "closed" : "asked to let go") + ", " + freed + " MB freed");
                kind = forced ? HomeView.NOTE_DONE : HomeView.NOTE_INFO;
                said = forced ? Ui.trf("Apps closed · {n} MB freed", "n", freed)
                        : Ui.trf("{n} MB freed. To close every app, accept “Allow USB debugging?” on the TV and try again.", "n", freed);
            } catch (RuntimeException e) {
                AppLog.w("free up memory: " + e);
                said = Ui.tr("Couldn't free up memory.");
            } finally {
                busy = false;
            }
            String text = said;
            int k = kind;
            main.post(() -> done.say(text, k));
        });
    }

    static final String SLEEP = "power:sleep", RESTART = "power:restart", SHUT_DOWN = "power:off";

    /** SLEEP, RESTART or SHUT_DOWN. */
    static void power(Context c, String how, Done done) {
        Context app = c.getApplicationContext();
        String cmd = SLEEP.equals(how) ? "input keyevent KEYCODE_POWER" : RESTART.equals(how) ? "reboot" : "reboot -p";
        io.execute(() -> {
            Adb adb;
            try {
                adb = Adb.connect(app, 10_000, null);
            } catch (IOException | RuntimeException e) {
                AppLog.w("turn off: " + e.getMessage());
                main.post(() -> done.say(Ui.tr("Couldn't do that: accept “Allow USB debugging?” on the TV and try again."), HomeView.NOTE_ERROR));
                return;
            }
            try {
                AppLog.w("turn off: " + cmd);
                adb.shell(cmd);
            } catch (IOException | RuntimeException e) {
                // A restart or a shutdown takes ADB down while it answers: that's it working, not a failure.
                AppLog.w("turn off: " + cmd + " ended the connection (" + e.getMessage() + ")");
            } finally {
                try { adb.close(); } catch (Exception ignored) {}
            }
        });
    }

    private static List<String> closable(Context c) {
        PackageManager pm = c.getPackageManager();
        Set<String> out = new LinkedHashSet<>();
        Set<String> keep = new LinkedHashSet<>();
        keep.add(c.getPackageName());
        keep.add("com.google.android.katniss");   // the Assistant behind the remote's mic button
        Intent live = HomeApps.liveTv(c);
        if (live != null && live.getComponent() != null) keep.add(live.getComponent().getPackageName());
        if (live != null && live.getPackage() != null) keep.add(live.getPackage());
        for (String key : new String[] {Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES}) {
            String v = Settings.Secure.getString(c.getContentResolver(), key);
            if (v != null) for (String part : v.split(":")) if (part.indexOf('/') > 0) keep.add(part.substring(0, part.indexOf('/')));
        }
        for (String category : new String[] {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                ApplicationInfo a = r.activityInfo.applicationInfo;
                boolean system = (a.flags & ApplicationInfo.FLAG_SYSTEM) != 0, updated = (a.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                if (system && !updated) continue;   // a piece of the TV
                if (keep.contains(a.packageName) || !HomeMode.mayTurnOff(a.packageName)) continue;
                out.add(a.packageName);
            }
        }
        return new ArrayList<>(out);
    }

    /** MemAvailable, in kB (0 when unreadable). */
    private static long available() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.startsWith("MemAvailable:")) return Long.parseLong(line.replaceAll("[^0-9]", ""));
            }
        } catch (IOException | NumberFormatException ignored) {
        }
        return 0;
    }
}
