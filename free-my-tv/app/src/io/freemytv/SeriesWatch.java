package io.freemytv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * The series you follow, in the background while the home screen is on: how far you got in their episodes (EpisodePlays,
 * from the files Watching and PlaybackListener keep) and which new ones have aired (NewEpisodes, from TMDB). The rules are
 * in those plain classes; this is the disk and the wire.
 */
final class SeriesWatch {
    private static final long LOOK_EVERY = 60_000L, FAILED_WAIT = 15 * 60_000L;

    private final Context context;
    private final Recs recs;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean busy;
    private volatile EpisodePlays plays = new EpisodePlays();
    private volatile NewEpisodes fresh;   // null: not read yet, or turned off
    private long filesStamp = -1, lookAt;

    /** `changed` runs on the main thread when a position or a mark did. */
    SeriesWatch(Context c, Recs recs, Runnable changed) {
        context = c.getApplicationContext();
        this.recs = recs;
        this.changed = changed;
    }

    /** From the home screen's tick: cheap when there's nothing to do. */
    void tick() {
        if (busy) return;
        busy = true;
        recs.background(() -> {
            try {
                readPlays();   // first: an episode already watched is no news
                look();
            } catch (Exception e) {   // nothing may leave this thread: three crashes send the TV back to its own home screen
                AppLog.w("series: " + e);
            } finally {
                busy = false;
            }
        });
    }

    /** Your latest play of an episode, or null. */
    EpisodePlays.Play play(int show, int season, int episode) {
        return plays.of(show, season, episode);
    }

    // MARK: - How far you got

    private void readPlays() {
        File stremio = Watching.seriesFile(context), sessions = Watching.sessionsFile(context), played = Watching.playedFile(context);
        long stamp = 0;
        for (File f : new File[] {stremio, sessions, played}) stamp = stamp * 31 + f.lastModified() + f.length();
        if (stamp == filesStamp) return;
        filesStamp = stamp;
        EpisodePlays out = new EpisodePlays();
        if (Watching.hasStremioAccount()) {
            for (Watching.Entry e : Watching.readEntries(stremio)) {
                int[] at = Titles.stremioEpisode(e.mediaId);
                if (at != null) out.add(e.pickId, at[0], at[1], e.position, e.duration, e.at, EpisodePlays.done(e.position, e.duration));
            }
        }
        for (File f : new File[] {sessions, played}) {
            for (Watching.Entry e : Watching.readEntries(f)) {
                int[] at = Titles.episode(e.title, e.subtitle);
                if (at != null) out.add(series(e), at[0], at[1], e.position, e.duration, e.at, e.played);
            }
        }
        plays = out;
        if (out.apply(recs.watched())) recs.watchedChanged();
        main.post(changed);
    }

    /** The TMDB id of the series a session plays: the one opened from our cards, or the one its address names; 0: not known for sure. */
    private int series(Watching.Entry e) {
        if ("tv".equals(e.pickKind) && Titles.isOf(e.title, e.pickTitle)) return e.pickId;
        Recs.Pick p = recs.pickByLink(e.showLink);
        return p != null && "tv".equals(p.kind) ? p.id : 0;
    }

    // MARK: - New episodes

    private File file() {
        return new File(ProfileStore.dir(context), "new-episodes.txt");
    }

    private void look() {
        if (!Prefs.newEpisodes()) {   // on again later: it starts afresh, not with all that aired meanwhile
            fresh = null;
            //noinspection ResultOfMethodCallIgnored
            file().delete();
            return;
        }
        if (!Recs.hasKey(context)) return;
        long now = System.currentTimeMillis();
        if (now < lookAt && lookAt - now <= FAILED_WAIT) return;
        lookAt = now + LOOK_EVERY;
        NewEpisodes state = fresh != null ? fresh : NewEpisodes.parse(Watching.read(file()));
        state.follow(followed());
        fresh = state;
        List<Integer> due = state.due(now);
        for (int id : due) {
            try {
                ask(state, id, now);
            } catch (IOException | JSONException | RuntimeException e) {
                boolean gone = e instanceof Recs.HttpError && ((Recs.HttpError) e).code == 404;
                state.failed(id, gone, now);
                AppLog.w("new episodes of tv:" + id + ": " + e.getMessage());
                if (gone) continue;
                lookAt = now + FAILED_WAIT;   // the line or TMDB is down: the others wait too
                break;
            }
        }
        if (!due.isEmpty()) {
            save(state);
            AppLog.w("new episodes: " + due.size() + " series looked at, " + state.notices().size() + " to tell");
        }
    }

    /** With episodes marked or opened, then on the watchlist (the last added first); never one you're not interested in. */
    private Set<Integer> followed() {
        Set<Integer> out = new LinkedHashSet<>(recs.watched().shows());
        List<String> watchlist = new ArrayList<>(Account.watchlist(context));
        Collections.reverse(watchlist);
        for (String key : watchlist) if (key.startsWith("tv:")) out.add(Integer.parseInt(key.substring(3)));
        out.removeIf(id -> Feedback.DOWN.equals(Account.verdict(context, "tv:" + id)));
        return out;
    }

    private void ask(NewEpisodes state, int id, long now) throws IOException, JSONException {
        JSONObject o = recs.api("/tv/" + id + "?language=" + Recs.lang());
        Map<Integer, Integer> counts = new HashMap<>();
        JSONArray seasons = o.optJSONArray("seasons");
        for (int i = 0; seasons != null && i < seasons.length(); i++) {
            JSONObject s = seasons.getJSONObject(i);
            counts.put(s.optInt("season_number"), s.optInt("episode_count"));
        }
        String status = o.optString("status");
        state.answer(id, o.optString("name"), air(o.optJSONObject("last_episode_to_air")), air(o.optJSONObject("next_episode_to_air")), counts,
                status.equals("Ended") || status.equals("Canceled"), recs.watched(), now, TimeZone.getDefault());
    }

    private static NewEpisodes.Air air(JSONObject o) {
        return o == null ? null : new NewEpisodes.Air(o.optInt("season_number"), o.optInt("episode_number"), Recs.date(o.optString("air_date")));
    }

    private void save(NewEpisodes state) {
        synchronized (state) {   // the older text never lands last
            Watching.write(file(), state.text());
        }
    }

    /** What the bell hasn't been told yet. */
    List<NewEpisodes.Notice> notices() {
        NewEpisodes state = fresh;
        return state == null ? new ArrayList<>() : state.notices();
    }

    /** The bell takes a notice, once (false: it was taken already). */
    boolean take(NewEpisodes.Notice n) {
        final NewEpisodes state = fresh;
        if (state == null || !state.take(n)) return false;
        recs.background(() -> { if (fresh == state) save(state); });
        return true;
    }
}
