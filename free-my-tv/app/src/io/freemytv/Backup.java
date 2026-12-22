package io.freemytv;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

/**
 * A copy of what you set up, kept outside the app's data. TCL's TV Manager (com.tcl.guard, Deep Cleanup > App data >
 * Clean all) clears the data of every app it lists, ours too: the TMDB token (the watchlist, what you rated), the
 * shelf's order, the tabs, the mode. The copy is in the TV shell's /data/local/tmp (no app can read it), written and
 * read through the TV's own ADB. A data clear also takes {@link #MARKER}: the next run restores the copy, then
 * restarts the app so every process reads it.
 */
final class Backup {
    private static final String DIR = "/data/local/tmp/freemytv-backup";
    private static final String STATE = "files/home-state.json";
    /** Relative to the app's data folder: the first profile's and the home's; the others' follow from these (Household.paths). Not the caches, photos or the ADB key (a new one is approved after a clear). */
    private static final String[] FILES = {
            "files/recs/tmdb-token", "files/recs/profile.json", "files/recs/outbox.json", "files/recs/feedback.json",
            "files/recs/account.json", "files/recs/shown.json", "files/recs/episodes.txt", "files/recs/new-episodes.txt",
            "files/recs/simkl-token.json", "files/recs/simkl-sync.json", "files/recs/simkl-films.txt", STATE, "files/remote-keys.txt", "files/" + Household.FILE, "files/keys.properties",
            "files/watching/sessions.json", "files/watching/stremio.json", "files/watching/jellyfin.json", "files/watching/hidden.json",
            "files/watching/launched.json", "files/watching/played.json", "files/watching/stremio-series.json", "shared_prefs/settings.xml", "shared_prefs/home-ui.xml",
    };
    private static final String MARKER = "files/backup-marker";
    private static final long EVERY_MS = 60 * 60_000L, RETRY_MS = 2 * 60_000L;
    private static long lastAsked = -EVERY_MS;

    private Backup() {}

    /**
     * From the home screen (any process): at most hourly, the main process copies the files; every 2 minutes while a
     * restore waits (nobody accepted "Allow USB debugging?" yet).
     */
    static void soon(Context c) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastAsked < (new File(c.getDataDir(), MARKER).exists() ? EVERY_MS : RETRY_MS)) return;
        lastAsked = now;
        ModeJob.schedule(c, ModeJob.BACKUP, null, 30_000);
    }

    /** Something you set changed (any process): copied 5 s later; a new call replaces the one waiting. */
    static void changed(Context c) {
        ModeJob.schedule(c, ModeJob.BACKUP, null, 5_000);
    }

    /** In the main process (ModeJob). */
    static void syncNow(Context c) {
        File data = c.getDataDir(), marker = new File(data, MARKER);
        boolean cleared = !marker.exists();
        // After a clear our ADB key is new: the TV asks "Allow USB debugging?", so wait for an answer.
        try (Adb adb = Adb.connect(c, cleared ? 120_000 : 10_000, null)) {
            if (cleared) {
                String from = has(adb, DIR) ? DIR : has(adb, DIR + ".new") ? DIR + ".new" : null;
                if (from != null) {
                    synchronized (HomeMode.RUN) {   // never while a switch runs: restart() would stop it half way
                        int n = restore(c, adb, data, from);
                        touch(marker);
                        AppLog.w("backup: the app's data was cleared, " + n + " files restored; restarting");
                        // The clear also turned off the remote buttons' service and Continue Watching's listener.
                        HomeMode.bootCheck(c);
                        restart(c);
                    }
                    return;
                }
                touch(marker);   // the first run with backups: nothing to restore
            }
            int n = save(adb, data, People.now(c));
            AppLog.w("backup: " + n + " files kept");
        } catch (IOException | RuntimeException e) {
            AppLog.w("backup: " + e.getMessage());
        }
    }

    private static int save(Adb adb, File data, Household all) throws IOException {
        String tmp = DIR + ".new";
        run(adb, "rm -rf " + tmp + " && mkdir -p " + tmp + " && chmod 700 " + tmp);
        int n = 0;
        for (String path : all.paths(FILES)) {
            File f = new File(data, path);
            if (!f.isFile()) continue;
            String b64 = Base64.encodeToString(Files.readAllBytes(f.toPath()), Base64.NO_WRAP), out = tmp + "/" + name(path);
            // Base64 needs no quoting; 64 KB per command stays under ADB's message size.
            for (int i = 0; i < b64.length() || i == 0; i += 65536) {
                run(adb, "echo -n " + b64.substring(i, Math.min(b64.length(), i + 65536)) + " >> " + out);
            }
            n++;
        }
        // A power cut between the two leaves only .new, which restore() reads then.
        run(adb, "rm -rf " + DIR + " && mv " + tmp + " " + DIR);
        return n;
    }

    /** A command that prints nothing when it works (a full disk must not replace the good copy with a cut one). */
    private static void run(Adb adb, String command) throws IOException {
        String said = adb.shell(command).trim();
        if (!said.isEmpty()) throw new IOException(said);
    }

    private static int restore(Context c, Adb adb, File data, String from) throws IOException {
        // Everything read first: the files then land together, right before the restart (a process of ours that
        // saves its settings in between would write its empty ones over them).
        java.util.Map<String, byte[]> read = new java.util.LinkedHashMap<>();
        for (String path : saved(adb, from).paths(FILES)) {
            // A switch made since the clear (only a finished one writes "error") is newer than the copy's mode.
            if (path.equals(STATE) && HomeMode.state(c).has("error")) continue;
            String b64 = adb.shell("cat " + from + "/" + name(path) + " 2>/dev/null").trim();
            if (b64.isEmpty()) continue;
            try {
                read.put(path, Base64.decode(b64, Base64.NO_WRAP));
            } catch (IllegalArgumentException e) {
                AppLog.w("backup: " + path + " unreadable, skipped");
            }
        }
        int n = 0;
        for (java.util.Map.Entry<String, byte[]> e : read.entrySet()) {
            String path = e.getKey();
            byte[] bytes = e.getValue();
            File f = new File(data, path), part = new File(f.getPath() + ".part");
            //noinspection ResultOfMethodCallIgnored
            f.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (!part.renameTo(f)) throw new IOException("could not restore " + path);
            n++;
        }
        return n;
    }

    /** Whose files the copy has. */
    private static Household saved(Adb adb, String from) throws IOException {
        String b64 = adb.shell("cat " + from + "/" + name("files/" + Household.FILE) + " 2>/dev/null").trim();
        try {
            if (!b64.isEmpty()) return Household.parse(new String(Base64.decode(b64, Base64.NO_WRAP), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            AppLog.w("backup: profiles unreadable, only the first one's files come back");
        }
        return new Household();
    }

    /** Every process of ours reads its settings again: the others go first, then this one. The home screen comes back. */
    private static void restart(Context c) {
        ActivityManager am = c.getSystemService(ActivityManager.class);
        if (am != null && am.getRunningAppProcesses() != null) {
            for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                if (p.pid != Process.myPid()) Process.killProcess(p.pid);
            }
        }
        Process.killProcess(Process.myPid());
    }

    private static boolean has(Adb adb, String dir) throws IOException {
        return adb.shell("[ -d " + dir + " ] && echo yes").trim().equals("yes");
    }

    private static void touch(File f) throws IOException {
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        if (!f.exists() && !f.createNewFile()) throw new IOException("could not write " + f);
    }

    static String name(String path) {
        return path.replace('/', '_');
    }
}
