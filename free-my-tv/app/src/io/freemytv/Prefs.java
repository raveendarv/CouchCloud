package io.freemytv;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Settings changed on the TV itself (Free My TV > Settings). config.properties only gives the first
 * values; anything the user changes here wins. Read from the :home process (home screen, screensaver, settings).
 */
final class Prefs {
    private Prefs() {}

    /** Remote keys we handle, with the app each opens until the user picks another. Codes read from the TCL's log. */
    static final int KEY_NETFLIX = 4062, KEY_YOUTUBE = 190, KEY_PRIME = 4099, KEY_TCL_CHANNEL = 4020;
    /** The Netflix button on Vestel TVs and Formovie projectors: STEM_1, which the TV hands to its Netflix key receiver (dumpsys window policy). */
    static final int KEY_STEM_NETFLIX = KeyEvent.KEYCODE_STEM_1;
    /** KTC's (NextStar) Tabii button: BUTTON_8, which the TV hands to its hot-key receiver (its log: "keycode = 195"). */
    static final int KEY_KTC_TABII = KeyEvent.KEYCODE_BUTTON_8;
    /** Xiaomi's Mi button: BUTTON_4, which the TV hands to its GlobalKeyReceiver for PatchWall (its log: "keyCode = 191"). */
    static final int KEY_MI = KeyEvent.KEYCODE_BUTTON_4;
    /** Sony's app buttons, as SONY_KEY + scan code (read from a BRAVIA's log; the key codes are shared). */
    static final int SONY_KEY = 100_000;
    static final int KEY_SONY_CORE = SONY_KEY + 496, KEY_SONY_NETFLIX = SONY_KEY + 583, KEY_SONY_DISNEY = SONY_KEY + 491,
            KEY_SONY_PRIME = SONY_KEY + 490, KEY_SONY_YOUTUBE = SONY_KEY + 485, KEY_SONY_CRUNCHYROLL = SONY_KEY + 507,
            KEY_SONY_PLAY = SONY_KEY + 587;   // the Google Play button of older remotes: BUTTON_8 (BRAVIA 4K UR3, Android 10)
    /**
     * Xiaomi's app buttons (remotes sold in Russia), handed to its hot-key receiver (its log: "dealWithHotkey
     * keycode:199"). None has a default here: "Xiaomi default" (empty) leaves the key to the TV.
     */
    static final int KEY_XIAOMI_OKKO = KeyEvent.KEYCODE_BUTTON_13, KEY_XIAOMI_VK = KeyEvent.KEYCODE_BUTTON_1,
            KEY_XIAOMI_RUTUBE = KeyEvent.KEYCODE_BUTTON_16, KEY_XIAOMI_KION = KeyEvent.KEYCODE_BUTTON_11,
            KEY_XIAOMI_WINK = KeyEvent.KEYCODE_BUTTON_10, KEY_XIAOMI_IVI = KeyEvent.KEYCODE_BUTTON_12;
    static final int[] KEYS = RemoteKeys.SONY
            ? new int[] {KEY_SONY_CORE, KEY_SONY_NETFLIX, KEY_SONY_DISNEY, KEY_SONY_PRIME, KEY_SONY_YOUTUBE, KEY_SONY_CRUNCHYROLL,
                    KEY_SONY_PLAY}
            : RemoteKeys.STEM_NETFLIX ? new int[] {KEY_STEM_NETFLIX}
            : RemoteKeys.KTC ? new int[] {KEY_KTC_TABII}
            : RemoteKeys.XIAOMI ? new int[] {KEY_MI, KEY_XIAOMI_OKKO, KEY_XIAOMI_VK, KEY_XIAOMI_RUTUBE, KEY_XIAOMI_KION,
                    KEY_XIAOMI_WINK, KEY_XIAOMI_IVI}
            : new int[] {KEY_NETFLIX, KEY_YOUTUBE, KEY_PRIME, KEY_TCL_CHANNEL};

    /** Bumped by every change: screens compare it to know when to redraw. */
    static volatile int version;

    private static Context app;

    static void init(Context c) {
        app = c.getApplicationContext();
        migrateKeys();   // before anything reads the button choices
        Ui.applyLanguage();   // the language picked on the TV, now that it can be read
    }

    /** The app's context in this process (null before App.onCreate). */
    static Context context() {
        return app;
    }

    /** What each profile has of its own: tabs, languages, Jellyfin user, new episodes. The first one's are in sp(), as ever. */
    private static SharedPreferences own() {
        return app.getSharedPreferences(People.prefs("settings"), Context.MODE_PRIVATE);
    }

    private static SharedPreferences sp() {
        return app.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /**
     * Reads the file again if another process changed it. On Android 11 the screensaver runs in the main process
     * (ScreensaverAlone), which otherwise keeps the values it first read, whatever the settings screen in :home saves.
     */
    @SuppressWarnings("deprecation")
    static void reload() {
        String before = language();
        app.getSharedPreferences("settings", Context.MODE_MULTI_PROCESS);
        app.getSharedPreferences(People.prefs("settings"), Context.MODE_MULTI_PROCESS);
        Keys.reload();
        version++;
        if (!language().equals(before)) Ui.applyLanguage();
    }

    /**
     * A setting changed: the backup follows. Not during the first setup: it goes through the TV's ADB, whose "Allow USB
     * debugging?" would come up in the middle of it (the switch to Free My TV asks, says why, and backs up).
     */
    static void changed() {
        if (!FirstRun.OPEN.equals(sp().getString("setup", ""))) Backup.changed(app);
    }

    private static void put(String key, String value) { put(sp(), key, value); }

    private static void put(SharedPreferences in, String key, String value) {
        in.edit().putString(key, value).apply();
        version++;
        changed();
    }

    private static void put(String key, boolean value) {
        sp().edit().putBoolean(key, value).apply();
        version++;
        changed();
    }

    // MARK: - Language and units

    /** "auto" or a language code as picked ("pt", "fr", "zh-CN"…); Ui.applyLanguage finds its catalogue. */
    static String language() {
        String v = app == null ? Config.LANGUAGE : sp().getString("language", Config.LANGUAGE);
        v = v.trim();
        return v.isEmpty() || v.equalsIgnoreCase("auto") ? "auto" : v;
    }

    static void setLanguage(String v) { put("language", v); Ui.applyLanguage(); }

    /** "auto", "C" or "F". */
    static String temperature() {
        String v = sp().getString("temperature", Config.TEMPERATURE).trim().toUpperCase(Locale.ROOT);
        return v.startsWith("F") ? "F" : v.startsWith("C") ? "C" : "auto";
    }

    static void setTemperature(String v) { put("temperature", v); }

    /** "auto" (dark from sunset to sunrise), "light" or "dark": config.properties "theme" until Home Settings changes it. */
    static String theme() {
        String v = sp().getString("theme", Config.THEME.trim().toLowerCase(Locale.ROOT));
        return v.equals("light") || v.equals("dark") ? v : "auto";
    }

    static void setTheme(String v) { put("theme", v); }

    /** The home screen's tabs, ids comma separated in display order (Tabs.all); config.properties "tabs" until changed. */
    static String tabs() {
        int format = own().getInt("tabsFormat", 0);
        if (format < 3) {
            String saved = format == 2 ? own().getString("tabs", null) : null;
            String migrated = saved == null ? firstTabs() : Rows.migrateMyList(saved);
            own().edit().putString("tabs", migrated).putInt("tabsFormat", 3).apply();
        }
        // My library joins at the end once Jellyfin is connected; after the tabs were changed with it there, the list says it all.
        String csv = own().getString("tabs", Config.TABS);
        return JellyfinUser.on() && !own().getBoolean("tabsLibrary", false) ? Rows.withTab(csv, "library") : csv;
    }
    static void setTabs(String csv) {
        if (JellyfinUser.on()) own().edit().putBoolean("tabsLibrary", true).apply();
        put(own(), "tabs", csv);
    }

    private static String firstTabs() {
        if (!Config.GENERIC) return Rows.withTab(Config.TABS, "mylist");
        List<String> guess = contentLanguages();
        own().edit().putString("contentLanguages", String.join(",", guess)).apply();   // with the tabs made from them
        return Languages.tabs(Config.TABS, new ArrayList<>(), guess);
    }

    private static volatile String languagesCsv;   // what languagesList was read from: asked for on every tick and redraw
    private static volatile List<String> languagesList;

    /** The languages of the films and series you watch, in order; null until they are chosen (then the built-in tabs apply). */
    static List<String> contentLanguages() {
        String csv = app == null ? null : own().getString("contentLanguages", null);
        if (csv == null) return Config.GENERIC ? Languages.guess(Ui.language, Locale.getDefault().getLanguage()) : null;
        List<String> list = languagesList;
        if (list != null && csv.equals(languagesCsv)) return list;
        list = java.util.Collections.unmodifiableList(Languages.parse(csv));
        if (list.isEmpty()) return null;
        languagesList = list;
        languagesCsv = csv;
        return list;
    }

    /** Never empty. The tabs follow (Languages.tabs). */
    static void setContentLanguages(List<String> languages) {
        String tabs = Languages.tabs(tabs(), Tabs.editable(), languages);
        own().edit().putString("contentLanguages", String.join(",", languages)).apply();
        setTabs(tabs);
    }

    /** The Jellyfin user picked in Home Settings (its id, or its name), "" when none was. */
    static String jellyfinUser() { return own().getString("jellyfinUser", ""); }
    static String jellyfinUserName() { return own().getString("jellyfinUserName", ""); }

    static void setJellyfinUser(String id, String name) {
        own().edit().putString("jellyfinUserName", name).apply();
        put(own(), "jellyfinUser", id);
    }

    // MARK: - City

    // A build without a city (--generic) starts from the TV's time zone: its main city, and that city's country.
    static String city() { return sp().getString("city", zone() == null ? Config.CITY : zone()[3]).trim(); }
    static String latitude() { return sp().getString("latitude", zone() == null ? Config.LATITUDE : zone()[1]); }
    static String longitude() { return sp().getString("longitude", zone() == null ? Config.LONGITUDE : zone()[2]); }

    private static volatile String zoneId;
    private static volatile String[] zoneFound;

    /** The time zone's {country, latitude, longitude, city}; null in a build that has a city, or without a place's zone. */
    private static String[] zone() {
        if (!Config.GENERIC) return null;
        String id = java.util.TimeZone.getDefault().getID();
        if (!id.equals(zoneId)) {
            zoneFound = Zones.find(id);
            zoneId = id;
        }
        return zoneFound;
    }

    /** Two letters: the country of the TV's time zone (its language's, without one). */
    static String country() {
        String c = zone() == null ? Locale.getDefault().getCountry() : zone()[0];
        return c.matches("[A-Z]{2}") ? c : "US";
    }

    /** The country for "what streams where": TMDB's and JustWatch's region. */
    static String region() {
        String v = sp().getString("region", Config.TMDB_REGION).trim().toUpperCase(Locale.ROOT);
        return v.isEmpty() ? country() : v;
    }

    static void setRegion(String v) { put("region", v); }

    private static final String EURO = "AT BE BG CY DE EE ES FI FR GR HR IE IT LT LU LV MT NL PT SI SK";

    /** config.properties "currency", else the region's: reais, euros, or dollars (the ones Binance has pairs in). */
    static String currency() {
        if (!Config.CURRENCY.trim().isEmpty()) return Config.CURRENCY.trim().toUpperCase(Locale.ROOT);
        String c = region();
        return c.equals("BR") ? "BRL" : EURO.contains(c) ? "EUR" : "USD";
    }

    static void setCity(String name, String latitude, String longitude) {
        sp().edit().putString("city", name).putString("latitude", latitude).putString("longitude", longitude).apply();
        changed();
        version++;
    }

    /** The home screen's soft click when moving and opening. */
    static boolean sounds() { return sp().getBoolean("sounds", true); }
    static void setSounds(boolean on) { put("sounds", on); }

    /** A notice when a new episode of a series you follow has aired (NewEpisodes). */
    static boolean newEpisodes() { return own().getBoolean("newEpisodes", true); }
    static void setNewEpisodes(boolean on) {
        own().edit().putBoolean("newEpisodes", on).apply();
        version++;
        changed();
    }

    /** Asks GitHub once a day whether there is a newer version (Updates). A build of your own: only if you turn it on. */
    static boolean updates() { return sp().getBoolean("updates", Config.GENERIC); }
    static void setUpdates(boolean on) { put("updates", on); }

    /** The first setup (SettingsActivity) is still to be done. Decided once, before anything else is written here. */
    static boolean setupPending() {
        String saved = sp().getString("setup", null);
        File files = app.getFilesDir();
        boolean used = new File(files, Keys.FILE).exists() || new File(files, "recs").exists() || new File(files, "watching").exists()
                || HomeMode.state(app).has("error");   // only a finished switch writes it
        boolean pending = FirstRun.pending(saved, !sp().getAll().isEmpty(), used, !Keys.tmdb().isEmpty());
        String now = pending ? FirstRun.OPEN : FirstRun.DONE;
        if (!now.equals(saved)) sp().edit().putString("setup", now).apply();
        return pending;
    }

    static void setupDone() { sp().edit().putString("setup", FirstRun.DONE).apply(); }

    // MARK: - Widgets and coins

    static boolean weather() { return sp().getBoolean("weather", true); }
    static void setWeather(boolean on) { put("weather", on); }

    static boolean quotes() { return sp().getBoolean("quotes", Config.SHOW_CRYPTO); }
    static void setQuotes(boolean on) { put("quotes", on); }

    /** Your photos (Photos, sent from a computer) on the screensaver and behind the home screen, once imported. */
    static boolean photos() { return sp().getBoolean("photos", true); }
    static void setPhotos(boolean on) { put("photos", on); }

    static boolean coin(int i) { return sp().getBoolean("coin" + i, true); }
    static void setCoin(int i, boolean on) { put("coin" + i, on); }

    // MARK: - Shelf

    /** Packages on the home shelf, in order; null until the user edits it (then the built-in list applies). */
    static List<String> shelf() {
        String v = sp().getString("shelf", null);
        if (v == null) return null;
        List<String> out = new ArrayList<>();
        for (String p : v.split(",")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    static void setShelf(List<String> packages) {
        StringBuilder sb = new StringBuilder();
        for (String p : packages) sb.append(sb.length() == 0 ? "" : ",").append(p);
        put("shelf", sb.toString());
    }

    // MARK: - Top buttons

    /**
     * The round buttons at the top right, in order: "live", "inputs" and/or "settings". null until the user edits
     * them (then HomeApps.TOP_DEFAULT applies); empty when they took all three off.
     */
    static List<String> topButtons() {
        String v = sp().getString("topButtons", null);
        if (v == null) return null;
        List<String> out = new ArrayList<>();
        for (String p : v.split(",")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    static void setTopButtons(List<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (String p : keys) sb.append(sb.length() == 0 ? "" : ",").append(p);
        sp().edit().putInt("topFormat", TOP_FORMAT).apply();
        put("topButtons", sb.toString());
    }

    /**
     * Which buttons the saved list has been offered: 1 = Free up memory and Turn off, 2 = Wi-Fi in the place of HDMI
     * Inputs. A list saved before one of them existed gets it once (HomeApps.topButtonKeys); Top Buttons takes it off.
     */
    static final int TOP_FORMAT = 4;   // 3: reordered once, Turn off first; 4: Live TV taken off once

    static int topFormat() {
        return sp().getInt("topFormat", sp().getBoolean("topCare", false) ? 1 : 0);
    }

    // MARK: - Remote buttons

    private static String defaultApp(int keyCode) {
        switch (keyCode) {
            case KEY_NETFLIX: case KEY_STEM_NETFLIX: return "com.netflix.ninja";
            case KEY_YOUTUBE: return "com.google.android.youtube.tv";
            case KEY_PRIME: return "com.amazon.amazonvideo.livingroom";
            case KEY_TCL_CHANNEL: return "";
            case KEY_MI: return HomeMode.PKG;   // our home screen: the remote has no other Home button
            default: return "";
        }
    }

    // The key service runs in its own small process (:keys), so that a busy home screen can never delay the TV's keys.
    // SharedPreferences are not shared between processes, so these few values live in a tiny file both processes read.
    // The service asks on every key: the values stay in memory and the file is read again only when it changes.
    private static File keysFile() {
        return new File(app.getFilesDir(), "remote-keys.txt");
    }

    private static final String[] keyApps = new String[KEYS.length];   // null = the default
    private static long keysStamp = Long.MIN_VALUE;

    /** A temporary file per process (two can start together after an update), synced before it replaces the old one. */
    private static boolean writeKeys(String text) {
        File tmp = new File(app.getFilesDir(), "remote-keys." + android.os.Process.myPid() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        return tmp.renameTo(keysFile());
    }

    /** Choices saved before they moved to the file (in SharedPreferences) are copied there once. */
    private static void migrateKeys() {
        if (keysFile().exists()) return;
        SharedPreferences old = sp();
        boolean any = false;
        for (int key : KEYS) any |= old.contains("key" + key);
        if (!any) return;
        StringBuilder sb = new StringBuilder();
        for (int key : KEYS) sb.append(key).append('=').append(old.getString("key" + key, defaultApp(key))).append('\n');
        writeKeys(sb.toString());
    }

    /** Package the key opens ("" = nothing). */
    static String keyApp(int keyCode) {
        synchronized (keyApps) {
            File f = keysFile();
            long stamp = f.lastModified() * 31 + f.length();   // 0 without the file: every key opens its default
            if (stamp != keysStamp) {
                keysStamp = stamp;
                java.util.Arrays.fill(keyApps, null);
                if (stamp != 0) {
                    try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                        String line;
                        while ((line = r.readLine()) != null) {
                            for (int i = 0; i < KEYS.length; i++) {
                                String prefix = KEYS[i] + "=";
                                if (line.startsWith(prefix)) keyApps[i] = line.substring(prefix.length());
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }
            for (int i = 0; i < KEYS.length; i++) if (KEYS[i] == keyCode && keyApps[i] != null) return keyApps[i];
            return defaultApp(keyCode);
        }
    }

    static void setKeyApp(int keyCode, String pkg) {
        StringBuilder sb = new StringBuilder();
        for (int key : KEYS) sb.append(key).append('=').append(key == keyCode ? pkg : keyApp(key)).append('\n');
        if (writeKeys(sb.toString())) {
            version++;
            changed();
        }
    }
}
