package io.freemytv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Connected Services: which services are set up, disconnecting one, and what the phone's page (SetupServer) shows and
 * does. A key is tried against its service before it is saved (Keys). One instance per opening of the settings screen;
 * nothing typed is logged, shown again or put in an error, and an exception's message neither (it can hold the address
 * that was asked, key included).
 */
final class Services implements SetupServer.Page {
    static final int TMDB = 0, ACCOUNT = 1, STREMIO = 2, JELLYFIN = 3, RADARR = 4, WATCHMODE = 5, SIMKL = 6, COUNT = 7;
    private static final String[] IDS = {"tmdb", "account", "stremio", "jellyfin", "radarr", "watchmode", "simkl"};
    private static final String[][] NAMES = {{"tmdb_key"}, {}, {"stremio_auth_key"}, {"jellyfin_token", "jellyfin_user", "jellyfin_name"},
            {"radarr_url", "radarr_key", "qbittorrent_url"}, {"watchmode_key"}, {}};
    private static final String TMDB_V3 = "https://api.themoviedb.org/3", TMDB_V4 = "https://api.themoviedb.org/4";

    private final Context context;
    private final Runnable changed;
    /** TMDB's request token, between "Start" and "Finish" (it lasts 15 minutes there, this page 10). */
    private volatile String requestToken = "";
    private volatile int noticeFor = -1;
    private volatile String notice = "";
    private volatile boolean failed;

    /** `changed` runs on the server's thread after a service was connected. */
    Services(Context c, Runnable changed) {
        context = c.getApplicationContext();
        this.changed = changed;
    }

    static String name(int service) {
        switch (service) {
            case TMDB: return "TMDB";
            case ACCOUNT: return Ui.tr("TMDB account");
            case STREMIO: return "Stremio";
            case JELLYFIN: return "Jellyfin";
            case RADARR: return "Radarr";
            case SIMKL: return "Simkl";
            default: return "Watchmode";
        }
    }

    static boolean connected(Context c, int service) {
        switch (service) {
            case TMDB: return !Keys.tmdb().isEmpty();
            case ACCOUNT: return Account.token(c) != null && !Account.tokenRefused(c);
            case STREMIO: return !Keys.stremio().isEmpty();
            case JELLYFIN: return JellyfinUser.on();
            case RADARR: return !Keys.radarrUrl().isEmpty() && !Keys.radarr().isEmpty();
            case SIMKL: return SimklTv.get(c).connected();
            default: return !Keys.watchmode().isEmpty();
        }
    }

    static void disconnect(Context c, int service) throws IOException {
        if (service == SIMKL) {
            SimklTv.get(c).disconnect();
            return;
        }
        if (service == JELLYFIN) {
            try {
                Jellyfin.signOut(Keys.jellyfinUrl(), Keys.jellyfin());
            } catch (IOException e) {
                AppLog.w("connected services: " + e.getMessage());   // it is off: the token goes from here all the same
            }
        }
        if (service == ACCOUNT) {
            Account.unlink(c);
        } else {
            Map<String, String> empty = new HashMap<>();
            for (String name : NAMES[service]) empty.put(name, "");   // over config.properties' value too
            Keys.save(empty);
        }
        applied(c, service);
    }

    /** What is kept about the service's old key goes; the home screen starts over by itself (Prefs.version). */
    private static void applied(Context c, int service) {
        if (service == STREMIO) {
            Watching.get(c).stremioChanged();
            StremioStreams.forget();
        } else {
            Recs.get(c).keysChanged(service);
        }
    }

    /** The TV's address on the home network (its Wi-Fi or cable, never a VPN's), or null. */
    static InetAddress lan(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities can = cm.getNetworkCapabilities(n);
            LinkProperties link = cm.getLinkProperties(n);
            if (can == null || link == null || !can.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    || !(can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || can.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            for (LinkAddress a : link.getLinkAddresses()) {
                if (a.getAddress() instanceof java.net.Inet4Address && a.getAddress().isSiteLocalAddress()) return a.getAddress();
            }
        }
        return null;
    }

    // MARK: - The page

    @Override public String html() {
        List<SetupPage.Service> all = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            boolean on = connected(context, i);
            SetupPage.Service s = new SetupPage.Service(IDS[i], i == RADARR ? "Radarr · qBittorrent" : name(i), on, on ? Ui.tr("Connected") : Ui.tr("Not connected"));
            s.button = Ui.tr("Connect");
            describe(i, s);
            if (i == JELLYFIN && !jellyfinCode.isEmpty()) {
                s.notice = jellyfinHelp();
            } else if (i == noticeFor) {
                s.notice = notice;
                s.failed = failed;
            }
            all.add(s);
        }
        return SetupPage.html(Ui.locale().toLanguageTag(), Ui.tr("Connected Services"),
                Ui.tr("Connect what you use; everything here is optional. What you save goes to your TV and takes the place of what was there."),
                warning(), all);
    }

    static String warning() {
        return Ui.tr("This page is not encrypted: someone on your home network could read what you send. Use it only on a network you trust.");
    }

    private void describe(int service, SetupPage.Service s) {
        switch (service) {
            case TMDB:
                s.help = Ui.tr("Picks, pictures and search. Free: create an account at themoviedb.org, then copy the API Read Access Token from Settings → API.");
                s.link = "https://www.themoviedb.org/settings/api";
                s.linkText = "themoviedb.org/settings/api";
                s.field("tmdb_key", Ui.tr("API Read Access Token (or API Key)"), "text");
                break;
            case ACCOUNT:
                s.help = Ui.tr("Your ratings and your watchlist, on the TV and on themoviedb.org alike.");
                if (!Keys.tmdb().startsWith("eyJ")) {
                    s.help += " " + Ui.tr("First connect TMDB above with the API Read Access Token (the long one): the API Key can't do this.");
                    s.button = "";
                } else if (requestToken.isEmpty()) {
                    s.button = Ui.tr("Start");
                } else {
                    s.help = Ui.tr("Approve Free My TV on themoviedb.org, then come back to this page and press Finish.");
                    s.link = "https://www.themoviedb.org/auth/access?request_token=" + requestToken;
                    s.linkText = Ui.tr("Approve on themoviedb.org");
                    s.button = Ui.tr("Finish");
                }
                break;
            case STREMIO:
                s.help = Ui.tr("Continue Watching from your Stremio library. Your e-mail and password go to Stremio once, to sign in; the TV keeps only the session key Stremio answers with.");
                s.field("email", Ui.tr("E-mail"), "email").field("password", Ui.tr("Password"), "password");
                break;
            case JELLYFIN:
                s.help = jellyfinWhat();
                s.field("jellyfin_url", Ui.trf("Address, like {example}", "example", "192.168.1.50:8096"), "text", Keys.jellyfinUrl());
                break;
            case RADARR:
                s.help = Ui.tr("Downloads from a movie's page. The key: Radarr's Settings → General → API Key. For qBittorrent (speed, pause and resume), let your home network in without a password: Tools → Options → Web UI → Bypass authentication for clients in whitelisted IP subnets.");
                s.field("radarr_url", Ui.trf("Address, like {example}", "example", "192.168.1.50:7878"), "text").field("radarr_key", Ui.tr("API key"), "text")
                        .field("qbittorrent_url", Ui.trf("qBittorrent's address, like {example} (empty: without it)", "example", "192.168.1.50:8080"), "text");
                break;
            case SIMKL:   // its own page asks for the code the TV shows: nothing to type here
                s.help = Ui.tr("What you watch, kept the same on the TV and on Simkl. Connect it from the TV: press OK on Simkl there.");
                s.link = "https://simkl.com/";
                s.linkText = "simkl.com";
                s.button = "";
                break;
            default:
                s.help = Ui.tr("A pick opens at the title's own page in more apps. Free key at watchmode.com.");
                s.link = "https://api.watchmode.com/";
                s.linkText = "api.watchmode.com";
                s.field("watchmode_key", Ui.tr("API key"), "text");
        }
    }

    @Override public String post(Map<String, String> form) {
        int service = Arrays.asList(IDS).indexOf(form.get("service"));
        if (service < 0 || service == SIMKL) return "";   // Simkl has no form
        String error;
        boolean waiting = service == JELLYFIN || (service == ACCOUNT && requestToken.isEmpty());   // "Start": nothing is connected yet
        try {
            error = connect(service, form);
        } catch (IOException | JSONException | RuntimeException e) {
            AppLog.w("connected services: " + IDS[service] + ": " + e.getClass().getSimpleName());
            error = Ui.trf("{name} didn't answer. Try again in a moment.", "name", service == ACCOUNT ? "TMDB" : name(service));
        }
        failed = error != null;
        notice = failed ? error : waiting ? "" : Ui.tr("Connected");
        noticeFor = service;
        if (!failed && !waiting) {
            applied(context, service);
            changed.run();
        }
        return IDS[service];
    }

    /** Tries what was typed and saves it; null when it is saved, else what is wrong with it. */
    private String connect(int service, Map<String, String> form) throws IOException, JSONException {
        Map<String, String> save = new HashMap<>();
        for (String name : service == JELLYFIN ? new String[] {"jellyfin_url"} : NAMES[service]) {
            if (service == STREMIO) continue;   // Stremio's key isn't typed
            String v = form.getOrDefault(name, "").trim();
            if (name.endsWith("_url")) {
                if (v.isEmpty() && name.equals("qbittorrent_url")) {
                    save.put(name, "");
                    continue;
                }
                v = HomeNet.address(v);
                int is = HomeNet.judge(v);
                if (is == HomeNet.MALFORMED) return Ui.trf("That isn't an address. It looks like {example}.", "example", "192.168.1.50:8080");
                if (is == HomeNet.NOT_FOUND) return Ui.tr("There is no computer with that name on your network. Try its IP address.");
                if (is == HomeNet.PUBLIC) return Ui.tr("That address is outside your home network, so it must start with https://.");
            } else if (!v.matches("[!-~]{8,2048}")) {
                return Ui.tr("That doesn't look like a key: copy it whole, without spaces.");
            }
            save.put(name, v);
        }
        switch (service) {
            case TMDB: {
                String key = save.get("tmdb_key");
                boolean bearer = key.startsWith("eyJ");
                int code = https("GET", TMDB_V3 + "/authentication" + (bearer ? "" : "?api_key=" + URLEncoder.encode(key, "UTF-8")), bearer ? key : null, null, null);
                if (code == 401 || code == 403) return Ui.trf("{name} refused that key.", "name", "TMDB");
                if (code != 200) throw new IOException("HTTP " + code);
                requestToken = "";   // it belongs to the key before
                break;
            }
            case ACCOUNT:
                return linkAccount();
            case STREMIO: {
                String email = form.getOrDefault("email", "").trim(), password = form.getOrDefault("password", "");
                if (email.isEmpty() || password.isEmpty()) return Ui.tr("Type your e-mail and your password.");
                JSONObject reply = Watching.postJson("https://api.strem.io/api/login", new JSONObject().put("email", email).put("password", password));
                JSONObject refused = reply.optJSONObject("error"), result = reply.optJSONObject("result");
                if (refused != null) return Ui.trf("Stremio refused: {error}", "error", refused.optString("message", "?"));
                String key = result == null ? "" : result.optString("authKey");
                if (key.isEmpty()) throw new IOException("no session key");
                save.put("stremio_auth_key", key);
                break;
            }
            case JELLYFIN:
                return signInJellyfin(context, save.get("jellyfin_url"), changed);
            case RADARR: {
                String error = problem(name(RADARR), Radarr.check(save.get("radarr_url"), save.get("radarr_key")));
                if (error != null) return error;
                String qbit = save.get("qbittorrent_url");
                int is = qbit.isEmpty() ? Radarr.OK : Radarr.checkQbittorrent(qbit);
                if (is == Radarr.UNAUTHORIZED) return Ui.tr("qBittorrent asks for a password: let your home network in without one, as described above.");
                error = problem("qBittorrent", is);
                if (error != null) return error;
                break;
            }
            default: {
                int code = https("GET", "https://api.watchmode.com/v1/status/?apiKey=" + URLEncoder.encode(save.get("watchmode_key"), "UTF-8"), null, null, null);   // costs no credits
                if (code == 401 || code == 403) return Ui.trf("{name} refused that key.", "name", "Watchmode");
                if (code != 200) throw new IOException("HTTP " + code);
            }
        }
        Keys.save(save);
        return null;
    }

    // MARK: - Jellyfin's code

    private static final int JELLYFIN_TRIES = 200;   // every 3 s: ten minutes, as long as Jellyfin keeps a code
    private static volatile String jellyfinCode = "";   // waiting to be approved
    private static final java.util.concurrent.atomic.AtomicInteger jellyfinTurn = new java.util.concurrent.atomic.AtomicInteger();   // a newer code takes over

    static String jellyfinWhat() {
        return Ui.tr("Your own library on the home screen: what is new, and what you haven't finished. No password here: Jellyfin gives a code that you approve where you are signed in.");
    }

    static String jellyfinCode() { return jellyfinCode; }

    static String jellyfinHelp() {
        return jellyfinCode.isEmpty() ? "" : Ui.trf("Your code: {code}. In Jellyfin on your phone or computer, signed in as yourself, open your profile → Quick Connect and enter it. The TV shows when it is connected.", "code", jellyfinCode);
    }

    /** Asks for a code and, in the background, waits until it is approved: then `done`. Null, or what went wrong. Off the UI thread. */
    static String signInJellyfin(Context c, String url, Runnable done) {
        final int turn = jellyfinTurn.incrementAndGet();
        jellyfinCode = "";
        final String device = "freemytv-" + android.provider.Settings.Secure.getString(c.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID) + "-" + People.me().id;
        final String version = Updates.installed(c);
        final Jellyfin.Code code;
        try {
            code = Jellyfin.begin(url, device, version);
        } catch (Jellyfin.Failure e) {
            return e.state == Jellyfin.UNAUTHORIZED ? Ui.tr("Quick Connect is off on this Jellyfin: turn it on in its Dashboard → General.")
                    : problem(name(JELLYFIN), e.state == Jellyfin.UNREACHABLE ? Radarr.UNREACHABLE : Radarr.BAD_ANSWER);
        }
        jellyfinCode = code.code;
        Thread wait = new Thread(() -> {
            try {
                for (int i = 0; i < JELLYFIN_TRIES && turn == jellyfinTurn.get(); i++) {
                    Thread.sleep(3000);
                    String[] got;
                    try {
                        got = Jellyfin.finish(url, device, version, code);
                    } catch (Jellyfin.Failure e) {
                        if (e.state == Jellyfin.UNREACHABLE) continue;
                        throw e;
                    }
                    if (got == null) continue;
                    if (turn != jellyfinTurn.get()) return;
                    Map<String, String> save = new HashMap<>();
                    save.put("jellyfin_url", url);
                    save.put("jellyfin_token", got[0]);
                    save.put("jellyfin_user", got[1]);
                    save.put("jellyfin_name", got[2]);
                    Keys.save(save);
                    jellyfinCode = "";
                    applied(c, JELLYFIN);
                    done.run();
                    return;
                }
            } catch (IOException | InterruptedException | RuntimeException e) {
                AppLog.w("connected services: jellyfin: " + e.getClass().getSimpleName());
            } finally {
                if (turn == jellyfinTurn.get()) jellyfinCode = "";
            }
        }, "jellyfin-code");
        wait.setDaemon(true);
        wait.start();
        return null;
    }

    private static String problem(String name, int state) {
        switch (state) {
            case Radarr.OK: return null;
            case Radarr.UNAUTHORIZED: return Ui.trf("{name} refused that key.", "name", name);
            case Radarr.UNREACHABLE: return Ui.trf("{name} doesn't answer at that address. Is the computer on, and is the port right?", "name", name);
            default: return Ui.trf("Something answers at that address, but it isn't {name}.", "name", name);
        }
    }

    /** TMDB's v4 sign-in, as tools/recs/recs.py auth does it: a request token, your approval on their site, the access token. */
    private String linkAccount() throws IOException, JSONException {
        StringBuilder answer = new StringBuilder();
        if (requestToken.isEmpty()) {
            int code = https("POST", TMDB_V4 + "/auth/request_token", Keys.tmdb(), new JSONObject(), answer);
            if (code == 401 || code == 403) return Ui.trf("{name} refused that key.", "name", "TMDB");
            String token = code == 200 ? new JSONObject(answer.toString()).optString("request_token") : "";
            if (!token.matches("[A-Za-z0-9._~-]+")) throw new IOException("HTTP " + code);
            requestToken = token;
            return null;
        }
        int code = https("POST", TMDB_V4 + "/auth/access_token", Keys.tmdb(), new JSONObject().put("request_token", requestToken), answer);
        JSONObject o = code == 200 ? new JSONObject(answer.toString()) : new JSONObject();
        if (code >= 400 && code < 500 && code != 429) return Ui.tr("TMDB has no approval yet: open the link, approve, then press Finish.");
        String access = o.optString("access_token"), account = o.optString("account_id");
        if (access.isEmpty() || account.isEmpty()) throw new IOException("HTTP " + code);
        Account.link(context, access, account);
        requestToken = "";
        return null;
    }

    /** One https call; the HTTP code, and a 200's text in `answer`. Reads are tried twice (TMDB's connections get reset some evenings). */
    private static int https(String method, String url, String bearer, JSONObject body, StringBuilder answer) throws IOException {
        for (int tries = method.equals("GET") ? 2 : 1; ; ) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestMethod(method);
            c.setRequestProperty("Accept", "application/json");
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            try {
                if (body != null) {
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json;charset=utf-8");
                    c.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = c.getResponseCode();
                if (answer != null && code == 200) {
                    try (InputStream in = c.getInputStream()) {
                        byte[] b = new byte[4096];
                        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
                        for (int n; (n = in.read(b)) > 0; ) all.write(b, 0, n);
                        answer.append(all.toString("UTF-8"));
                    }
                }
                return code;
            } catch (java.net.SocketException | javax.net.ssl.SSLException e) {
                if (--tries <= 0) throw e;
            } finally {
                c.disconnect();
            }
        }
    }
}
