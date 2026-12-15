package io.freemytv;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;

/** Builds the account's profile without making the recommendation fetcher wait for it. */
final class ProfileJob {
    private static final int CORPUS_MAX = 2000;
    private final ExecutorService worker = Ui.background(1);
    private volatile long retryAt;
    private volatile boolean running;
    private volatile Boolean homeProcess;

    synchronized void consider(Context c, Recs recs) {
        if (Boolean.FALSE.equals(homeProcess) || running || SystemClock.elapsedRealtime() < retryAt) return;
        running = true;
        try {
            worker.execute(() -> {
                try {
                    if (homeProcess == null) homeProcess = ProfileProcess.isHome(c.getPackageName(), processName());
                    if (!homeProcess) return;
                    if (Account.token(c) == null || Account.tokenRefused(c) || !Account.pulledHere(c)) return;
                    long now = System.currentTimeMillis(), built = ProfileStore.get(c).builtAt;
                    if (built > 0 && built <= now && now - built <= ProfileBuildPolicy.DAY) return;
                    retryAt = ProfileBuildPolicy.nextTryAt(SystemClock.elapsedRealtime(), false);
                    if (!build(c, recs)) retryAt = ProfileBuildPolicy.nextTryAt(SystemClock.elapsedRealtime(), true);
                } catch (Exception e) {
                    retryAt = ProfileBuildPolicy.nextTryAt(SystemClock.elapsedRealtime(), false);
                    AppLog.w("profile build: " + e);
                } finally {
                    running = false;
                }
            });
        } catch (RuntimeException e) {
            retryAt = ProfileBuildPolicy.nextTryAt(SystemClock.elapsedRealtime(), false);
            running = false;
            AppLog.w("profile worker: " + e);
        }
    }

    private static String processName() throws IOException {
        if (Build.VERSION.SDK_INT >= 28) return Application.getProcessName();
        return ProfileProcess.nameFromCmdline(Files.readAllBytes(new File("/proc/self/cmdline").toPath()));
    }

    private static boolean build(Context c, Recs recs) throws Exception {
        Map<String, Double> rated = Account.rated(c);
        Set<String> favorites = Account.favorites(c), watchlist = Account.watchlist(c);
        Set<String> keys = new TreeSet<>(rated.keySet());
        keys.addAll(favorites);
        keys.addAll(watchlist);
        List<ProfileBuilder.Entry> library = new ArrayList<>();
        for (String key : keys) {
            library.add(new ProfileBuilder.Entry(key, rated.getOrDefault(key, 0.0), favorites.contains(key), watchlist.contains(key)));
        }

        File dir = ProfileStore.dir(c);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("can't create profile directory");
        Map<String, ProfileBuilder.Detail> details = fetchLibrary(new File(dir, "library.json"), keys, recs);

        File corpusFile = new File(dir, "corpus.json");
        Map<String, List<String>> corpus = readCorpus(corpusFile);
        recs.detailedFeatures().forEach((key, features) -> {
            corpus.remove(key);
            corpus.put(key, features);
        });
        Iterator<String> oldest = corpus.keySet().iterator();
        while (corpus.size() > CORPUS_MAX) {
            oldest.next();
            oldest.remove();
        }
        JSONObject savedCorpus = new JSONObject();
        for (Map.Entry<String, List<String>> row : corpus.entrySet()) savedCorpus.put(row.getKey(), new JSONArray(row.getValue()));
        write(corpusFile, savedCorpus);

        ProfileBuilder.Result result = ProfileBuilder.build(library, details, corpus, System.currentTimeMillis());
        File profileFile = ProfileStore.file(c);
        if (!result.canPublish()) {
            AppLog.w(profileFile.exists() ? "profile: 0 rated titles: kept the existing profile" : "profile: 0 rated titles: nothing to write");
            return false;
        }
        Profile p = result.profile;
        write(profileFile, new JSONObject().put("version", result.version).put("built", p.builtAt).put("rated", result.rated)
                .put("weights", new JSONObject(p.weights)).put("names", new JSONObject(p.names))
                .put("seen", new JSONArray(p.seen)).put("watchlist", new JSONArray(p.watchlist))
                .put("confidence", new JSONObject(p.confidence)));
        Backup.changed(c);
        AppLog.w("profile built: " + result.rated + " rated, " + details.size() + " library details, "
                + corpus.size() + " corpus titles, " + p.weights.size() + " features, " + p.seen.size() + " seen, "
                + p.watchlist.size() + " on the watchlist");
        return true;
    }

    private static Map<String, ProfileBuilder.Detail> fetchLibrary(File file, Set<String> keys, Recs recs) throws IOException, JSONException {
        if (keys.isEmpty()) return Collections.emptyMap();   // An empty pull must not erase the cache.
        Map<String, ProfileBuilder.Detail> details = readLibrary(file);
        details.keySet().retainAll(keys);
        int newlyFetched = 0;
        try {
            for (String key : keys) {
                if (details.containsKey(key)) continue;
                int colon = key.indexOf(':');
                String kind = key.substring(0, colon);
                ProfileBuilder.Detail d;
                try {
                    JSONObject raw = recs.api("/" + kind + "/" + key.substring(colon + 1) + "?language=en-US&append_to_response=credits,keywords");
                    d = ProfileBuilder.readDetail(raw.toString(), kind,
                            error -> AppLog.w("profile details " + key + ": " + error));
                } catch (JSONException e) {
                    AppLog.w("profile details " + key + ": " + e);
                    continue;
                } catch (Recs.HttpError e) {
                    if (e.code != 404) throw e;
                    AppLog.w("profile details " + key + ": " + e.getMessage());
                    continue;
                }
                if (d == null) continue;
                details.put(key, d);
                if (ProfileBuildPolicy.checkpointDue(++newlyFetched)) saveLibrary(file, details);
            }
        } finally {
            saveLibrary(file, details);
        }
        return details;
    }

    private static Map<String, ProfileBuilder.Detail> readLibrary(File file) throws IOException {
        Map<String, ProfileBuilder.Detail> details = new LinkedHashMap<>();
        JSONObject saved = read(file);
        for (Iterator<String> it = saved.keys(); it.hasNext(); ) {
            String key = it.next();
            try {
                JSONObject entry = saved.getJSONObject(key), labels = entry.getJSONObject("names");
                Map<String, String> names = new LinkedHashMap<>();
                for (Iterator<String> ids = labels.keys(); ids.hasNext(); ) {
                    String id = ids.next();
                    names.put(id, labels.getString(id));
                }
                details.put(key, new ProfileBuilder.Detail(strings(entry.getJSONArray("features")), names, entry.getString("language")));
            } catch (JSONException e) {
                AppLog.w("profile library cache " + key + ": " + e);
            }
        }
        return details;
    }

    private static void saveLibrary(File file, Map<String, ProfileBuilder.Detail> details) throws IOException, JSONException {
        JSONObject saved = new JSONObject();
        for (Map.Entry<String, ProfileBuilder.Detail> row : details.entrySet()) {
            ProfileBuilder.Detail d = row.getValue();
            saved.put(row.getKey(), new JSONObject().put("features", new JSONArray(d.features))
                    .put("names", new JSONObject(d.names)).put("language", d.language));
        }
        write(file, saved);
    }

    private static Map<String, List<String>> readCorpus(File file) throws IOException {
        Map<String, List<String>> corpus = new LinkedHashMap<>();
        JSONObject saved = read(file);
        for (Iterator<String> it = saved.keys(); it.hasNext(); ) {
            String key = it.next();
            try {
                corpus.put(key, strings(saved.getJSONArray(key)));
            } catch (JSONException e) {
                AppLog.w("profile corpus cache " + key + ": " + e);
            }
        }
        return corpus;
    }

    private static List<String> strings(JSONArray array) throws JSONException {
        List<String> values = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) values.add(array.getString(i));
        return values;
    }

    private static JSONObject read(File file) throws IOException {
        if (file.exists()) {
            try {
                return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            } catch (JSONException e) {
                AppLog.w("profile cache " + file.getName() + ": " + e);
            }
        }
        return new JSONObject();
    }

    private static void write(File to, JSONObject json) throws IOException {
        File part = new File(to.getPath() + ".part." + Process.myPid());
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(json.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!part.renameTo(to)) throw new IOException("couldn't save " + to.getName());
    }
}
