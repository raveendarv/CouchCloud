package io.freemytv;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;

import java.io.File;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * Household on this TV. A process belongs to the profile that was active when it started, for as long as it lives: every
 * path below is that one's, so whatever is still under way for somebody ends up in their files, never in the next one's.
 * Switching writes who is next and starts :home and then the main process again (ModeJob.PEOPLE); a process that finds
 * itself out of date (stale) keeps its hands off. The :keys process only asks who is active now.
 */
final class People {
    private static volatile Household.Person me = new Household().now();   // this process's
    private static Household read = new Household();
    private static long readStamp = -1;
    private static boolean broken;   // the file is there but unreadable: never written over, it has the others' names
    /** The PIN was just given for these settings (a kids' profile); gone when they leave the screen. Of :home. */
    static volatile boolean unlocked;

    private People() {}

    /** Before anything reads a setting (App.onCreate). */
    static void init(Context c) {
        me = now(c).now();
    }

    static Household.Person me() { return me; }

    static boolean first() { return me.id == Household.FIRST; }

    /** The household as it is on disk now; not to be changed (edit()). Cheap: read again only when the file changed. */
    static synchronized Household now(Context c) {
        File f = new File(c.getFilesDir(), Household.FILE);
        long stamp = f.lastModified() * 31 + f.length();   // 0 without the file
        if (stamp == readStamp) return read;
        try {
            read = stamp == 0 ? new Household() : Household.parse(Watching.read(f));
            readStamp = stamp;
            broken = false;
        } catch (RuntimeException e) {   // what was read before stays (at the start: the first profile alone)
            AppLog.w("profiles: can't read them: " + e.getClass().getSimpleName());
            broken = true;
        }
        return read;
    }

    /** Somebody else is at the TV now, or this kids' profile was changed: this process is on its way out. */
    static boolean stale(Context c) {
        return !now(c).now().stamp().equals(me.stamp());
    }

    /** Changes the household and saves it. Off the UI thread; from :home
     * only (and the PIN's removal over adb, RecsInbox). `backup`: false for a PIN's tries. */
    static synchronized Household edit(Context c, boolean backup, Consumer<Household> change) throws IOException {
        Household h = Household.parse(now(c).json());
        if (broken) throw new IOException("profiles unreadable");
        change.accept(h);
        Simkl.write(new File(c.getFilesDir(), Household.FILE), h.json());
        readStamp = -1;
        if (backup) {
            Prefs.version++;   // the home screen: the profile's button, the names
            Backup.changed(c);
        }
        return now(c);
    }

    // MARK: - This process's paths

    static File dir(Context c) { return Household.dir(c.getFilesDir(), me.id); }

    static String prefs(String name) { return Household.prefs(name, me.id); }

    // MARK: - Another profile

    /**
     * `id` is at the TV from now on (the same one again: its kids' settings changed). Off the UI thread. The screens above
     * the home screen close and :home is stopped, which is no crash (Watchdog); Android starts the home screen again.
     */
    static void switchTo(Activity a, int id) throws IOException {
        Context c = a.getApplicationContext();
        edit(c, true, h -> h.active = h.get(id) == null ? Household.FIRST : id);
        // apply() may still have these in memory; what the files hold is written whole or not at all.
        for (String name : Household.OWN_PREFS) c.getSharedPreferences(prefs(name), Context.MODE_PRIVATE).edit().commit();
        for (String name : new String[] {"settings", "home-ui", "homedata"}) c.getSharedPreferences(name, Context.MODE_PRIVATE).edit().commit();
        asked(c);
        ModeJob.schedule(c, ModeJob.PEOPLE, null, 0);
        new Handler(Looper.getMainLooper()).post(() -> {
            if (HomeMode.AMAZON) a.finish(); else a.finishAffinity();   // on Fire OS the home screen shares their task
            Process.killProcess(Process.myPid());
        });
    }

    /** In the main process (ModeJob), never while a mode switch runs. Android starts it again: this job, the listener. */
    static void restartIfStale(Context c) {
        synchronized (HomeMode.RUN) {
            if (stale(c)) Process.killProcess(Process.myPid());
        }
    }

    /** Deletes a profile and all that is its own; signs Simkl out. Off the UI thread. False: it may not be deleted. */
    static boolean delete(Context c, int id) throws IOException {
        if (!now(c).mayDelete(id)) return false;
        edit(c, true, h -> h.delete(id));   // first: from here on nobody can switch to it
        File dir = Household.dir(c.getFilesDir(), id);
        try {
            SimklSync.disconnect(new Simkl(new File(dir, "recs"), Updates.installed(c), AppLog::w));
        } catch (IOException | RuntimeException e) {
            AppLog.w("profiles: Simkl: " + e.getClass().getSimpleName());
        }
        String token = Keys.of(dir, "jellyfin_token");
        try {
            if (!token.isEmpty()) Jellyfin.signOut(Keys.of(dir, "jellyfin_url"), token);
        } catch (IOException e) {
            AppLog.w("profiles: " + e.getMessage());   // it is off: the token is gone from here all the same
        }
        remove(dir);
        for (String name : Household.OWN_PREFS) c.deleteSharedPreferences(Household.prefs(name, id));
        return !dir.exists();
    }

    private static void remove(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) remove(x);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** What a profile is called on screen. */
    static String name(Household.Person p) {
        return !p.name.isEmpty() ? p.name : Ui.trf("Profile {n}", "n", p.id);
    }

    // MARK: - Who's watching, when the TV wakes

    private static boolean listening;

    /** From :home and from the main process (PlaybackListener), which goes on while an app is open. */
    static synchronized void listenForSleep(Context c) {
        if (listening) return;
        listening = true;
        final Context app = c.getApplicationContext();
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                //noinspection ResultOfMethodCallIgnored
                askedFile(app).delete();
            }
        }, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    }

    /** Asked since the TV last slept or started? The file holds which start that was. */
    private static File askedFile(Context c) { return new File(c.getFilesDir(), "people-asked"); }

    private static String start(Context c) {
        return String.valueOf(Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, 0));
    }

    static void asked(Context c) { Watching.write(askedFile(c), start(c)); }

    /** True once per waking, when it is turned on and there is a choice. */
    static boolean shouldAsk(Context c) {
        Household h = now(c);
        if (!h.ask || h.people.size() < 2 || start(c).equals(Watching.read(askedFile(c)))) return false;
        asked(c);
        return true;
    }
}
