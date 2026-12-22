package io.freemytv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * Simkl on this TV: SimklSync with the TV's own marks behind it (the episodes in Recs, the films rated on TMDB), its
 * threads and its sign-in. A film watched according to Simkl has no TMDB rating and gets none: it is kept in
 * files/recs/simkl-films.txt and counts as seen (Account.seen, verdict, watched). Lock order: SimklSync's, then
 * Recs's, Account's and `films`'s; so nothing calls SimklSync while holding one of those, it goes through `marks`.
 */
final class SimklTv implements SimklSync.Local {
    private static final String FILMS = "simkl-films.txt", MOVIE = "movie:";
    private static SimklTv instance;

    private final Context context;
    private final Simkl simkl;
    private final SimklSync sync;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** A first import can take a minute; a mark given meanwhile is noted at once, on the other. */
    private final ExecutorService runs = Ui.background(1), marks = Ui.background(1);
    private final Object filmLock = new Object();
    private volatile Set<String> films;   // Recs.key of each; never changed, only replaced
    private volatile boolean busy;
    private volatile SimklSync.Status status;

    static synchronized SimklTv get(Context c) {
        if (instance == null) instance = new SimklTv(c.getApplicationContext());
        return instance;
    }

    private SimklTv(Context c) {
        context = c;
        String version;
        try {
            version = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            version = "0";
        }
        simkl = new Simkl(ProfileStore.dir(c), version, AppLog::w);
        sync = new SimklSync(simkl, this);
        Set<String> read = new HashSet<>();
        for (String id : Watching.read(filmFile()).split("\n")) if (id.matches("[1-9][0-9]{0,8}")) read.add(MOVIE + id);
        films = read;
    }

    // MARK: - Running it

    /** From the home screen's tick, so only while it shows. `changed` runs on the main thread when marks came in. */
    void tick(Runnable changed) {
        run(false, changed);
    }

    /** "Sync now", and right after signing in. */
    void syncNow() {
        run(true, null);
    }

    private void run(boolean look, Runnable changed) {
        if (busy) return;
        busy = true;
        runs.execute(() -> {
            try {
                if (simkl.state() != Simkl.State.READY || !(look || sync.due()) || !Account.online(context)) return;
                if (sync.sync(look)) {
                    Recs.get(context).marksChanged();
                    if (changed != null) main.post(changed);
                }
            } catch (RuntimeException e) {   // nothing may leave this thread: three crashes send the TV back to its own home screen
                AppLog.w("simkl: " + e);
            } finally {
                busy = false;
                refreshStatus();
            }
        });
    }

    boolean busy() { return busy; }

    /** You marked these on the TV, or took them back (any thread, any lock). */
    void changed(Collection<Long> which, boolean on) {
        if (which.isEmpty()) return;
        marks.execute(() -> {
            try {
                sync.changed(which, on);
            } catch (IOException | RuntimeException e) {
                AppLog.w("simkl: a mark wasn't noted: " + e.getMessage());
            }
        });
    }

    // MARK: - Films

    boolean film(String key) { return films.contains(key); }

    Set<String> films() { return films; }

    /** Its rating on the TV changed, or it was taken back: from `was` watched to `on`. TMDB's rating is the record from here. */
    void film(String key, boolean was, boolean on) {
        if (!key.startsWith(MOVIE)) return;
        if (films.contains(key)) {
            synchronized (filmLock) {
                Set<String> next = new HashSet<>(films);
                next.remove(key);
                films = next;
            }
            marks.execute(() -> {
                try {
                    synchronized (filmLock) { saveFilms(films); }
                } catch (IOException e) {
                    AppLog.w("simkl: the films weren't saved: " + e.getMessage());
                }
            });
        }
        if (was != on) changed(Collections.singleton(SimklState.film(id(key))), on);
    }

    private static int id(String key) { return Integer.parseInt(key.substring(MOVIE.length())); }

    private File filmFile() { return new File(ProfileStore.dir(context), FILMS); }

    private void saveFilms(Set<String> keys) throws IOException {
        StringBuilder b = new StringBuilder();
        for (String key : new TreeSet<>(keys)) b.append(id(key)).append('\n');
        Simkl.write(filmFile(), b.toString());
    }

    // MARK: - The TV's marks, for SimklSync

    @Override public Set<Long> watched() {
        Set<Long> out = Recs.get(context).watchedMarks();
        if (out == null) return null;
        for (java.util.Map.Entry<String, Double> e : Account.rated(context).entrySet()) {
            if (e.getKey().startsWith(MOVIE) && e.getValue() > Outbox.DOWN_RATING) out.add(SimklState.film(id(e.getKey())));
        }
        for (String key : films) out.add(SimklState.film(id(key)));
        return out;
    }

    @Override public void apply(Set<Long> add, Set<Long> remove) throws IOException {
        synchronized (filmLock) {
            Set<String> next = new HashSet<>(films);
            for (long m : add) if (SimklState.isFilm(m)) next.add(MOVIE + SimklState.id(m));
            for (long m : remove) if (SimklState.isFilm(m)) next.remove(MOVIE + SimklState.id(m));   // one rated on TMDB stays
            if (!next.equals(films)) {
                saveFilms(next);
                films = next;
            }
        }
        Recs.get(context).marksFromSimkl(add, remove);
    }

    // MARK: - The settings

    /** As last read; refreshStatus() reads it again in the background. */
    SimklSync.Status status() { return status; }

    void refreshStatus() {
        marks.execute(() -> status = sync.status());
    }

    boolean connected() {
        SimklSync.Status s = status;
        return (s == null ? simkl.state() : s.state) == Simkl.State.READY;
    }

    void disconnect() throws IOException {
        SimklSync.disconnect(simkl);
        status = sync.status();
        Backup.changed(context);
    }

    /** One sign-in on the screen, until it ends or cancel(). */
    static final class SignIn {
        private volatile boolean cancelled;
        private volatile Simkl.Device device;

        void cancel() {
            cancelled = true;
            Simkl.Device d = device;
            if (d != null) d.cancel();
        }
    }

    /** On the main thread: `code` when there is one to show, then `end`: null, connected; else why not. Neither after cancel(). */
    SignIn signIn(Consumer<Simkl.Device> code, Consumer<String> end) {
        SignIn s = new SignIn();
        new Thread(() -> {
            String why;
            try {
                Simkl.Device d = simkl.start();
                s.device = d;
                if (s.cancelled) return;
                main.post(() -> { if (!s.cancelled) code.accept(d); });
                switch (simkl.connect(d)) {
                    case CONNECTED:
                        why = null;
                        status = sync.status();
                        Backup.changed(context);
                        syncNow();
                        break;
                    case CANCELLED: return;
                    case EXPIRED: why = Ui.tr("The code has expired. Press OK for a new one."); break;
                    case READ_ONLY: why = Ui.tr("Simkl didn't let the TV save what you watch. Press OK to try again."); break;
                    default: why = Ui.tr("Simkl refused the connection. Press OK to try again."); break;
                }
            } catch (IOException | RuntimeException e) {
                AppLog.w("simkl: sign-in: " + e.getMessage());
                why = Ui.trf("{name} didn't answer. Try again in a moment.", "name", "Simkl");
            }
            final String said = why;
            main.post(() -> { if (!s.cancelled) end.accept(said); });
        }, "simkl-sign-in").start();
        return s;
    }
}
