package io.freemytv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Free My TV's settings (the app's icon, "All Apps", or the gear on the home screen), in the style of Apple TV's
 * settings: the big symbol and title on the left, the list on the right with the focused row in white. "Home screen"
 * opens the Free My TV / Original choice (with a check on the current one); the switch runs in the main process
 * (HomeMode) and this screen only asks for it and follows the state file.
 */
public class SettingsActivity extends Activity {
    private SettingsView view;
    private DreamView preview;   // "Screensaver": the screensaver right here, without changing the system setting

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (openFireHome(getIntent()) || closedToKids()) return;
        Watchdog.install(this);
        Ui.init(this);
        boolean first = Prefs.setupPending();
        view = new SettingsView(this);
        setContentView(view);
        if (first && !getIntent().getBooleanExtra("screensaver", false)) view.guideTo(1);
    }

    /**
     * Fire TV: Amazon keeps the Home button, so the app's icon opens the home screen (FireHomeActivity) directly;
     * the gear on the home screen opens these settings (no launcher category).
     */
    private boolean openFireHome(Intent intent) {
        if (!HomeMode.AMAZON || intent == null || !(intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                || intent.hasCategory(Intent.CATEGORY_LAUNCHER)) || intent.getBooleanExtra("screensaver", false)) {
            return false;
        }
        startActivity(new Intent(this, FireHomeActivity.class));
        finish();
        return true;
    }

    @Override protected void onResume() {
        super.onResume();
        if (view == null || closedToKids()) return;
        view.resume();
        // From ADB: am start -n io.freemytv/.SettingsActivity --ez screensaver true (straight to the preview).
        if (preview == null && getIntent().getBooleanExtra("screensaver", false)) {
            getIntent().removeExtra("screensaver");
            view.pause();
            showPreview();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (openFireHome(intent)) return;
        setIntent(intent);
        if (intent.getBooleanExtra("update", false) && view != null) view.showUpdate();   // the bell's notice
    }

    @Override protected void onPause() {
        closePreview();     // before pausing the view: closing the preview resumes it (view.resume)
        if (view != null) view.pause();
        super.onPause();
    }

    /** A kids' profile gets here with the PIN only, and until this screen is left. */
    private boolean closedToKids() {
        if (!Kids.on() || People.unlocked) return false;
        startActivity(new Intent(this, ProfilesActivity.class));
        finish();
        return true;
    }

    @Override protected void onStop() {
        People.unlocked = false;
        super.onStop();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (preview != null) {
            // Like the real screensaver: arrows, OK or Back close it (other keys go on to the system).
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                    if (event.getAction() == KeyEvent.ACTION_UP) closePreview();
                    return true;
                default:
                    return super.dispatchKeyEvent(event);
            }
        }
        if (view.onKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    void showPreview() {
        preview = new DreamView(this);
        setContentView(preview);
        preview.start();
    }

    private void closePreview() {
        if (preview == null) return;
        preview.stop();
        preview = null;
        setContentView(view);
        view.resume();
    }

    static final class SettingsView extends View implements Choreographer.FrameCallback {
        private static final int MAIN = 0, HOME_CHOICE = 1, HOME_SETTINGS = 2, REMOTE_KEYS = 3, PICKER = 4, SHELF_EDIT = 5, SERVICES = 6;
        private static final float LIST_ROW_H = 68, LIST_ROW_GAP = 6;
        private static final int PICK_VISIBLE = 9;
        private static final float LIST_X = 1000, LIST_R = 1824, LIST_TOP = 186, ROW_GAP = 8, CHOICE_H = 104;
        // The main menu: nine rows, then the picks (with the Watchmode credit) and two notices, all on one 1080 px screen.
        private static final float MAIN_TOP = 130, ROW_H = 56, MAIN_GAP = 3;
        private static final int AMBER = 0xFFFFC266, INK = 0xFF1C1C1E;

        private final SettingsActivity activity;
        private final Scene scene = new Scene();
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Spring[] pop = new Spring[12];
        private final List<String> appPkgs = new ArrayList<>(), appLabels = new ArrayList<>();
        // The list picker (the app of a remote button): what it shows, which one is in use, where we are.
        private final List<String> pickLabels = new ArrayList<>();
        // The shelf editor (also the top buttons' one, with editingTop): what it can hold (selected ones first, in
        // order) and the selection.
        private final List<String[]> shelfRows = new ArrayList<>();
        private final List<String> shelfOrder = new ArrayList<>();
        private boolean editingTop, editingLanguages;
        private int pickFor, pickCurrent, pickScroll;   // pickFor: the remote button (index + 1)
        private static final int PICK_CITY = 0, PICK_LANGUAGE = -1, PICK_REGION = -2, PICK_PLACE = -3;   // PICK_PLACE: the setup's city, right or not
        /** The first setup's step: language, city, region, languages watched, services; 0 when it isn't running. */
        private int guide;
        private static final int GUIDE_STEPS = 5;
        private String update = "";   // a newer version of the app, "" without one
        private android.graphics.Bitmap updateCode;
        private final List<String[]> cities = new ArrayList<>();
        private String cityStatus = "";
        private final RectF tmp = new RectF(), rowRect = new RectF(), focusBox = new RectF();
        private JSONObject state = new JSONObject(), recs = new JSONObject();
        private boolean hasKey, hasWatchmode;
        private int screen = MAIN, focus;
        private boolean running, okDown, backDown, wasBusy;
        private StaticLayout errorLayout;   // the last error, wrapped (rebuilt only when it changes)
        private String errorShown;
        private final Spoken spoken;
        private long startedAt, lastNanos, pendingAt, lastSky;
        private int w, h;
        private float k = 1;
        private Paint title, listTitle, subtitle, version, rowLabel, rowValue, rowSub, header, cellLabel, cellValue, warn, spinner, white, shadow;
        private TextPaint notice;

        private final Runnable poll = new Runnable() {
            @Override public void run() {
                if (!running) return;
                state = HomeMode.state(getContext());
                hasKey = Recs.hasKey(getContext());
                hasWatchmode = !Keys.watchmode().isEmpty();
                if (screen == SERVICES) readServices();
                recs = Recs.status(getContext());
                readUpdate();
                boolean nowBusy = !busyText().isEmpty();
                if (nowBusy) pendingAt = 0;
                // A switch just ended: TalkBack reads how it went (the newest notice).
                JSONArray notices = state.optJSONArray("notices");
                if (wasBusy && !nowBusy && notices != null && notices.length() > 0) {
                    JSONObject newest = notices.optJSONObject(0);
                    if (newest != null) announceForAccessibility(newest.optString("text"));
                }
                wasBusy = nowBusy;
                invalidate();
                handler.postDelayed(this, busy() ? 500 : 2000);
            }
        };

        SettingsView(SettingsActivity a) {
            super(a);
            activity = a;
            for (int i = 0; i < pop.length; i++) pop[i] = new Spring(0.28f, 0.85f, 0);
            HomeData.Weather wx = HomeData.get(a).weather;
            Shaders.sky(scene.palette, System.currentTimeMillis(), wx.sunrise, wx.sunset);
            scene.setMotion(0.5f, 0.2f);
            scene.applyPalette();
            setFocusable(true);
            setContentDescription("Free My TV");
            // TalkBack: one item per row, id = row + 1.
            spoken = new Spoken(this, new Spoken.Source() {
                @Override public void items(List<Integer> out) { for (int i = 1; i <= rowCount(); i++) out.add(i); }
                @Override public String text(int id) { return id >= 1 && id <= rowCount() ? rowText(id - 1) : ""; }
                @Override public boolean bounds(int id, Rect out) {
                    if (id < 1 || id > rowCount()) return false;
                    rowBox(id - 1).round(out);
                    return true;
                }
                @Override public int focused() { return focus + 1; }
                @Override public void focus(int id) {
                    focus = id - 1;
                    invalidate();
                }
                @Override public void click(int id) { activate(); }
            });
        }

        @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
            return spoken;
        }

        /** A row as TalkBack reads it: its name and its value, as on screen. */
        private String rowText(int row) {
            switch (screen) {
                case MAIN: {
                    if (row == 0) {
                        String busyText = busyText();
                        String value = busy() ? (busyText.isEmpty() ? Ui.tr("Starting…") : busyText)
                                : freeActive() ? "Free My TV" : Ui.tr("Original");
                        return Ui.trf("Home Screen, {mode}", "mode", value);
                    }
                    String[] names = {Ui.tr("Screensaver, preview"), Ui.tr("Home Settings"),
                            Ui.tr("Shelf"), Ui.tr("Top Buttons"), Ui.tr("Remote Buttons"), Ui.tr("Connected Services"),
                            Ui.tr("Profiles") + (People.now(getContext()).people.size() > 1 ? ", " + People.name(People.me()) : ""), Ui.tr("TV Settings")};
                    return row - 1 < names.length ? names[row - 1] : "";
                }
                case HOME_CHOICE: {
                    String name = row == 0 ? "Free My TV, " + Ui.tr("no ads, with the new screensaver")
                            : "Original, " + Ui.tr("the TV's factory home screen");
                    boolean inUse = (row == 0) == freeActive();
                    return name + (inUse ? Ui.tr(". In use") : "") + ", " + Ui.trf("{i} of {n}", "i", row + 1, "n", 2);
                }
                case HOME_SETTINGS:
                case REMOTE_KEYS: {
                    boolean keys = screen == REMOTE_KEYS;
                    String[] labels = keys ? keyLabels() : settingLabels(), values = keys ? keyValues() : settingValues();
                    int at = keys ? row : pickScroll + row;
                    return at < labels.length ? labels[at] + ", " + values[at] : "";
                }
                case SERVICES:
                    return row == Services.COUNT ? Ui.tr("Finish") : Services.name(row) + ", " + serviceState(row);
                case PICKER: {
                    int at = pickScroll + row;
                    if (at >= pickLabels.size()) return "";
                    return pickLabels.get(at) + (at == pickCurrent ? Ui.tr(", selected") : "")
                            + ", " + Ui.trf("{i} of {n}", "i", at + 1, "n", pickLabels.size());
                }
                case SHELF_EDIT: {
                    int at = pickScroll + row;
                    if (at >= shelfRows.size()) return "";
                    String[] app = shelfRows.get(at);
                    int place = shelfOrder.indexOf(app[0]);
                    if (app[0].isEmpty()) return app[1];
                    if (editingLanguages) {
                        return app[1] + ", " + (place >= 0 ? Ui.trf("chosen, place {n}", "n", place + 1) : Ui.tr("not chosen"));
                    }
                    if (editingTop) {
                        return app[1] + ", " + (place >= 0 ? Ui.trf("in the top buttons, place {n}", "n", place + 1)
                                : Ui.tr("not in the top buttons"));
                    }
                    return app[1] + ", " + (place >= 0 ? Ui.trf("on the shelf, place {n}", "n", place + 1)
                            : Ui.tr("not on the shelf"));
                }
                default:
                    return "";
            }
        }

        private RectF rowBox(int row) {
            float top, height;
            if (screen == MAIN) {
                top = MAIN_TOP + row * (ROW_H + MAIN_GAP);
                height = ROW_H;
            } else if (screen == HOME_CHOICE) {
                top = LIST_TOP + 20 + row * (CHOICE_H + ROW_GAP);
                height = CHOICE_H;
            } else {
                top = LIST_TOP + 20 + row * (LIST_ROW_H + LIST_ROW_GAP);
                height = LIST_ROW_H;
            }
            focusBox.set(LIST_X * k, top * k, LIST_R * k, (top + height) * k);
            return focusBox;
        }

        void resume() {
            if (running) return;
            running = true;
            startedAt = SystemClock.uptimeMillis();
            lastNanos = 0;
            handler.post(poll);
            Choreographer.getInstance().postFrameCallback(this);
            if (screen == SERVICES) openSetup();
            spoken.readAgain();
            Photos.importInbox(getContext(), this::invalidate);   // photos a computer just sent
        }

        void pause() {
            running = false;
            closeSetup();
            handler.removeCallbacks(poll);
            Choreographer.getInstance().removeFrameCallback(this);
        }

        @Override public void doFrame(long frameTimeNanos) {
            if (!running) return;
            boolean moving = busy();
            for (Spring s : pop) moving |= !s.settled();
            if (moving || SystemClock.uptimeMillis() - lastSky >= 100) invalidate();
            Choreographer.getInstance().postFrameCallback(this);
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            w = width;
            h = height;
            k = w / 1920f;
            scene.setSize(w, h);
            Symbols.warm(getContext(), "sparkles", 150 * k);
            Symbols.warm(getContext(), "chevron_right", 22 * k);
            Symbols.warm(getContext(), "check", 26 * k);
            title = Ui.text(Ui.displaySemibold, 50 * k, 0xFFFFFFFF);
            title.setTextAlign(Paint.Align.CENTER);
            listTitle = Ui.text(Ui.displaySemibold, 34 * k, 0xFFFFFFFF);
            subtitle = Ui.text(Ui.regular, 26 * k, 0x99FFFFFF);
            bigCode = Ui.text(Ui.displaySemibold, 86 * k, 0xFFFFFFFF);
            bigCode.setTextAlign(Paint.Align.CENTER);
            bigCode.setLetterSpacing(0.14f);
            pill = Ui.text(Ui.medium, 28 * k, INK);
            pill.setTextAlign(Paint.Align.CENTER);
            stepNumber = Ui.text(Ui.medium, 22 * k, 0xFFFFFFFF);
            stepNumber.setTextAlign(Paint.Align.CENTER);
            stepText = new TextPaint(Ui.text(Ui.regular, 26 * k, 0xE6FFFFFF));
            stepsFor = "";
            subtitle.setTextAlign(Paint.Align.CENTER);
            version = Ui.text(Ui.regular, 22 * k, 0x66FFFFFF);
            version.setTextAlign(Paint.Align.CENTER);
            rowLabel = Ui.text(Ui.medium, 30 * k, 0xF2FFFFFF);
            rowValue = Ui.text(Ui.regular, 28 * k, 0x8CFFFFFF);
            rowValue.setTextAlign(Paint.Align.RIGHT);
            rowSub = Ui.text(Ui.regular, 23 * k, 0x8CFFFFFF);
            header = Ui.text(Ui.semibold, 21 * k, 0x73FFFFFF);
            header.setLetterSpacing(0.06f);
            cellLabel = Ui.text(Ui.regular, 25 * k, 0xD9FFFFFF);
            cellValue = Ui.numbers(Ui.regular, 25 * k, 0xD9FFFFFF);
            cellValue.setTextAlign(Paint.Align.RIGHT);
            warn = Ui.text(Ui.regular, 23 * k, AMBER);
            notice = new TextPaint(Ui.text(Ui.regular, 23 * k, 0xB3FFFFFF));
            spinner = new Paint(Paint.ANTI_ALIAS_FLAG);
            spinner.setStyle(Paint.Style.STROKE);
            spinner.setStrokeCap(Paint.Cap.ROUND);
            spinner.setStrokeWidth(3.5f * k);
            white = new Paint(Paint.ANTI_ALIAS_FLAG);
            white.setColor(0xFFF5F5F7);
            shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
            shadow.setMaskFilter(new BlurMaskFilter(22 * k, BlurMaskFilter.Blur.NORMAL));
        }

        private boolean busy() {
            return !busyText().isEmpty() || (pendingAt != 0 && SystemClock.uptimeMillis() - pendingAt < 10_000);
        }

        private String busyText() {
            long at = state.optLong("busyAt"), now = SystemClock.elapsedRealtime();
            boolean stale = now < at || now - at > 10 * 60_000L;
            return stale ? "" : state.optString("busy");
        }

        private boolean freeActive() {
            return HomeMode.FREE.equals(state.optString("mode")) && !state.optBoolean("homeReverted");
        }

        private int rowCount() {
            switch (screen) {
                case MAIN: return 9;
                case SERVICES: return Services.COUNT + (guide > 0 ? 1 : 0);   // the setup's Finish
                case HOME_CHOICE: return 2;
                case HOME_SETTINGS: return Math.min(SETTINGS_VISIBLE, settingLabels().length);
                case PICKER: return Math.min(PICK_VISIBLE, pickLabels.size());
                case SHELF_EDIT: return Math.min(PICK_VISIBLE, shelfRows.size());
                default: return Prefs.KEYS.length;
            }
        }

        @Override protected void onDraw(Canvas c) {
            if (w == 0) return;
            long now = System.nanoTime();
            float dt = lastNanos == 0 ? 1 / 60f : Math.min(0.05f, (now - lastNanos) / 1e9f);
            lastNanos = now;
            for (int i = 0; i < pop.length; i++) {
                pop[i].target = i == focus && i < rowCount() ? 1 : 0;
                pop[i].step(dt);
            }
            long up = SystemClock.uptimeMillis();
            float seconds = (up - startedAt) / 1000f;
            if (up - lastSky >= 100) {
                lastSky = up;
                scene.advance(seconds);
            }
            scene.drawBackground(c);

            if (screen == SERVICES) {
                drawServices(c);
                return;
            }
            float cx = 500 * k;
            if (screen == MAIN && updateCode != null) {   // a newer version: its page takes the symbol's place
                float bottom = drawCode(c, updateCode, 170 * k, 440 * k);
                c.drawText(Ui.trf("Free My TV {version} is out", "version", update), cx, bottom + 76 * k, title);
                c.drawText(Ui.tr("Scan it to see what's new and get it."), cx, bottom + 124 * k, subtitle);
                c.drawText(Ui.trf("Installed: {version}", "version", Updates.installed(getContext())), cx, bottom + 168 * k, version);
                drawMain(c, seconds);
                return;
            }
            // On the left: big symbol, title, description.
            Symbols.draw(getContext(), c, "sparkles", cx, 400 * k, 150 * k, 0xEBFFFFFF);
            c.drawText("Free My TV", cx, 612 * k, title);
            c.drawText(Ui.tr("Your TV's home screen and screensaver"), cx, 660 * k, subtitle);
            c.drawText(versionName(getContext()), cx, 704 * k, version);

            if (screen == MAIN) drawMain(c, seconds); else if (screen == HOME_CHOICE) drawChoice(c); else if (screen == PICKER) drawPicker(c); else if (screen == SHELF_EDIT) drawShelfEditor(c); else drawList(c);
        }

        private void drawMain(Canvas c, float seconds) {
            boolean working = busy();
            String busyText = busyText();
            String mode = freeActive() ? "Free My TV" : Ui.tr("Original");
            String[] labels = {Ui.tr("Home Screen"), Ui.tr("Screensaver"),
                    Ui.tr("Home Settings"), Ui.tr("Shelf"), Ui.tr("Top Buttons"),
                    Ui.tr("Remote Buttons"), Ui.tr("Connected Services"), Ui.tr("Profiles"), Ui.tr("TV Settings")};
            String[] values = {working ? "" : mode, Ui.tr("Preview"), "", "", "", "", "", People.now(getContext()).people.size() > 1 ? People.name(People.me()) : "", ""};
            for (int i = 0; i < labels.length; i++) {
                float y = (MAIN_TOP + i * (ROW_H + MAIN_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + ROW_H * k);
                float f = drawRowBackground(c, i);
                int ink = blend(0xF2FFFFFF, INK, f);
                rowLabel.setColor(ink);
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                c.drawText(labels[i], rowRect.left + 30 * k, base, rowLabel);
                float right = rowRect.right - 30 * k;
                if (i >= 2) {
                    float cw = Symbols.width(getContext(), "chevron_right", 22 * k);
                    Symbols.draw(getContext(), c, "chevron_right", right - cw / 2, rowRect.centerY(), 22 * k, blend(0x66FFFFFF, 0x991C1C1E, f));
                } else if (i == 0 && working) {
                    // Switching: the current step in place of the value, with the spinning arc.
                    String text = busyText.isEmpty() ? Ui.tr("Starting…") : busyText;
                    rowValue.setColor(blend(0xB3FFFFFF, 0xB31C1C1E, f));
                    String shown = TextUtils.ellipsize(text, new TextPaint(rowValue), 470 * k, TextUtils.TruncateAt.END).toString();
                    c.drawText(shown, right, base, rowValue);
                    float sx = right - rowValue.measureText(shown) - 26 * k;
                    spinner.setColor(blend(0xFFFFFFFF, INK, f));
                    Ui.spinner(c, sx, rowRect.centerY(), 12 * k, seconds * 1.3f, spinner);
                }
                if (!values[i].isEmpty()) {
                    if (i >= 2) right -= Symbols.width(getContext(), "chevron_right", 22 * k) + 14 * k;
                    rowValue.setColor(blend(0x8CFFFFFF, 0x8C1C1C1E, f));
                    c.drawText(values[i], right, base, rowValue);
                }
            }

            float y = (MAIN_TOP + labels.length * (ROW_H + MAIN_GAP) + 50) * k;
            String error = state.optString("error");
            if (working && busyText.equals(Ui.tr("Accept “Allow USB debugging?” on the TV (tick “Always allow”)."))) {
                drawHint(c, Ui.tr("On the TV: tick “Always allow” and press OK."),
                        LIST_X * k + 30 * k, y, warn);
                y += 46 * k;
            } else if (!working && !error.isEmpty()) {
                // The whole message, on up to five lines: some say what to do (the Wi-Fi one, #14).
                int width = Math.round(760 * k);
                if (errorLayout == null || !error.equals(errorShown) || errorLayout.getWidth() != width) {
                    errorShown = error;
                    errorLayout = StaticLayout.Builder.obtain(error, 0, error.length(), new TextPaint(warn), width)
                            .setMaxLines(5).setEllipsize(TextUtils.TruncateAt.END).build();
                }
                c.save();
                c.translate(LIST_X * k + 30 * k, y - errorLayout.getLineBaseline(0));
                errorLayout.draw(c);
                c.restore();
                y += errorLayout.getLineBaseline(errorLayout.getLineCount() - 1) - errorLayout.getLineBaseline(0) + 46 * k;
            }
            y = drawRecs(c, y);
            drawNotices(c, y + 56 * k);
        }

        /** A line under a list, made smaller when a language needs more than the list's width. */
        private void drawHint(Canvas c, String text, float x, float y, Paint p) {
            float room = LIST_R * k - x, width = p.measureText(text), size = p.getTextSize();
            if (width > room) p.setTextSize(size * room / width);
            c.drawText(text, x, y, p);
            p.setTextSize(size);
        }

        /** Home screen picks: status, and the credit TMDB asks for. */
        private float drawRecs(Canvas c, float y) {
            float x = LIST_X * k + 30 * k;
            c.drawText(Ui.tr("RECOMMENDATIONS"), x, y, header);
            String line;
            String error = recs.optString("error");
            int count = recs.optInt("count");
            if (!hasKey) line = Ui.tr("No TMDB key yet: add it in Connected Services.");
            else if (error.equals(Recs.NO_KNOWN_APPS)) line = Ui.tr("None of the TV's streaming apps can give picks.");
            else if (error.equals(Recs.NO_APPS)) line = Ui.trf("TMDB has none of the TV's apps for tmdb_region={region}.", "region", Prefs.region());
            else if (!error.isEmpty()) line = Ui.trf("Error: {error}.", "error", error);
            else if (count > 0) line = Ui.trf("On · {n} titles ready.", "n", count);
            else line = Ui.tr("Fetching titles…");
            long profileAt = recs.optLong("profile", 0);
            if (profileAt > 0 && count > 0 && error.isEmpty()) {
                line += " " + Ui.trf("Your profile from {date}.", "date",
                        java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, Ui.locale()).format(new java.util.Date(profileAt)));
            }
            org.json.JSONObject account = recs.optJSONObject("account");
            if (account != null && count > 0 && error.isEmpty()) {   // your TMDB account on the TV (Account.status)
                if (!account.optBoolean("token")) line += " " + Ui.tr("No TMDB account token on the TV yet.");
                else if (account.optBoolean("refused")) line += " " + Ui.tr("TMDB refused its token: connect the account again in Connected Services.");
                else if (account.optInt("pending") > 0) line += " " + Ui.plural("plural|one:{n} verdict waiting for TMDB.|other:{n} verdicts waiting for TMDB.", account.optInt("pending"));
                else if (account.optLong("pulledAt") > 0) line += " " + Ui.trf("TMDB account: {n} rated, {w} on the watchlist.", "n", account.optInt("rated"), "w", account.optInt("watchlist"));
            }
            c.drawText(TextUtils.ellipsize(line, notice, 790 * k, TextUtils.TruncateAt.END).toString(), x, y + 42 * k, notice);
            version.setTextAlign(Paint.Align.LEFT);
            drawHint(c, Ui.tr("This product uses the TMDB API but is not endorsed or certified by TMDB."), x, y + 78 * k, version);
            drawHint(c, hasWatchmode ? Ui.tr("Links to the titles by JustWatch and Watchmode.") : Ui.tr("Links to the titles by JustWatch."), x, y + 108 * k, version);
            version.setTextAlign(Paint.Align.CENTER);
            return y + 108 * k;
        }

        /** List row: no background; focused, white with a shadow (the Apple TV focus). Returns how focused it is. */
        private float drawRowBackground(Canvas c, int i) {
            float f = Ui.clamp(pop[i].value);
            if (f > 0.01f) {
                float s = 1 + 0.02f * f;
                float cx = rowRect.centerX(), cy = rowRect.centerY();
                tmp.set(cx - rowRect.width() * s / 2, cy - rowRect.height() * s / 2, cx + rowRect.width() * s / 2, cy + rowRect.height() * s / 2);
                float r = 18 * k * s;
                tmp.offset(0, 10 * k * f);
                shadow.setColor(Ui.alpha(0xFF000000, 0.4f * f));
                c.drawRoundRect(tmp, r, r, shadow);
                tmp.offset(0, -10 * k * f);
                white.setAlpha(Math.round(255 * f));
                c.drawRoundRect(tmp, r, r, white);
                rowRect.set(tmp);
            }
            return f;
        }

        private float drawComparison(Canvas c, float y) {
            float x = LIST_X * k + 30 * k, colA = LIST_R * k - 220 * k, colB = LIST_R * k - 30 * k;
            c.drawText(Ui.tr("COMPARISON"), x, y, header);
            cellValue.setColor(0x73FFFFFF);
            c.drawText(Ui.tr("Original"), colA, y, cellValue);
            c.drawText("Free My TV", colB, y, cellValue);
            cellValue.setColor(0xD9FFFFFF);
            JSONObject metrics = state.optJSONObject("metrics");
            JSONObject a = metrics == null ? null : metrics.optJSONObject(HomeMode.ORIGINAL);
            JSONObject b = metrics == null ? null : metrics.optJSONObject(HomeMode.FREE);
            String[][] rows = {{Ui.tr("Home button"), "homeMs"}, {Ui.tr("Free memory"), "memAvailableMB"},
                    {Ui.tr("Home screen memory"), "homePssMB"}};
            for (int i = 0; i < rows.length; i++) {
                float base = y + (46 + 40 * i) * k;
                c.drawText(rows[i][0], x, base, cellLabel);
                c.drawText(metric(a, rows[i][1]), colA, base, cellValue);
                c.drawText(metric(b, rows[i][1]), colB, base, cellValue);
            }
            return y + (46 + 40 * rows.length) * k;
        }

        private void drawNotices(Canvas c, float y) {
            float x = LIST_X * k + 30 * k;
            c.drawText(Ui.tr("NOTICES"), x, y, header);
            JSONArray notices = state.optJSONArray("notices");
            int shown = 0;
            for (int i = 0; notices != null && i < notices.length() && shown < 2; i++) {
                JSONObject o = notices.optJSONObject(i);
                if (o == null) continue;
                if (y + (42 + 38 * shown) * k > h - 20 * k) break;   // a long error above took its place
                String line = ago(o.optLong("at")) + " · " + o.optString("text");
                c.drawText(TextUtils.ellipsize(line, notice, 790 * k, TextUtils.TruncateAt.END).toString(), x, y + (42 + 38 * shown) * k, notice);
                shown++;
            }
            if (shown == 0) c.drawText(Ui.tr("None yet."), x, y + 42 * k, notice);
        }

        /** Home screen choice: Free My TV or the original, with a check on the one in use. */
        private void drawChoice(Canvas c) {
            Paint heading = Ui.text(Ui.displaySemibold, 34 * k, 0xFFFFFFFF);
            c.drawText(Ui.tr("Home Screen"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, heading);
            String[][] options = {{"Free My TV", Ui.tr("No ads, with the new screensaver")},
                    {Ui.tr("Original"), Ui.tr("The TV's factory home screen")}};
            int current = freeActive() ? 0 : 1;
            for (int i = 0; i < 2; i++) {
                float y = (LIST_TOP + 20 + i * (CHOICE_H + ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + CHOICE_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(blend(0xF2FFFFFF, INK, f));
                rowSub.setColor(blend(0x8CFFFFFF, 0x991C1C1E, f));
                c.drawText(options[i][0], rowRect.left + 30 * k, rowRect.top + 44 * k, rowLabel);
                c.drawText(options[i][1], rowRect.left + 30 * k, rowRect.top + 80 * k, rowSub);
                if (i == current) {
                    float cw = Symbols.width(getContext(), "check", 26 * k);
                    Symbols.draw(getContext(), c, "check", rowRect.right - 30 * k - cw / 2, rowRect.centerY(), 26 * k, blend(0xFFFFFFFF, INK, f));
                }
            }
            Paint hint = Ui.text(Ui.regular, 23 * k, 0x8CFFFFFF);
            drawHint(c, Ui.tr("Switching takes a few seconds; the screen blinks while it measures."), LIST_X * k + 30 * k,
                    (LIST_TOP + 20 + 2 * (CHOICE_H + ROW_GAP) + 40) * k, hint);
            drawComparison(c, (LIST_TOP + 20 + 2 * (CHOICE_H + ROW_GAP) + 130) * k);
        }

        private static int blend(int a, int b, float f) {
            int aa = a >>> 24, ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
            int ba = b >>> 24, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
            return (Math.round(aa + (ba - aa) * f) << 24) | (Math.round(ar + (br - ar) * f) << 16)
                    | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
        }

        private static String metric(JSONObject m, String key) {
            if (m == null || !m.has(key)) return "—";
            long v = m.optLong(key);
            if (key.equals("homeMs")) return Ui.trf("{n} ms", "n", v);
            if (key.equals("memAvailableMB") && v >= 1024) return Ui.trf("{n} GB", "n", String.format(Ui.locale(), "%.2f", v / 1024.0));
            return Ui.trf("{n} MB", "n", v);
        }

        private static String ago(long at) {
            long minutes = Math.max(0, (System.currentTimeMillis() - at) / 60_000);
            if (minutes < 1) return Ui.tr("now");
            if (minutes < 60) return Ui.trf("{n} min ago", "n", minutes);
            if (minutes < 48 * 60) return Ui.trf("{n} h ago", "n", minutes / 60);
            return Ui.plural("plural|one:{n} day ago|other:{n} days ago", minutes / 1440);
        }

        private static String versionName(Context c) {
            try {
                return "Free My TV " + c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                return "Free My TV";
            }
        }

        boolean onKey(KeyEvent e) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (down && focus > 0) focus--;
                    else if (down && scrolling() && pickScroll > 0) pickScroll--;
                    invalidate();
                    spoken.focusMoved();
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down && focus < rowCount() - 1) focus++;
                    else if (down && scrolling() && pickScroll + rowCount() < listSize()) pickScroll++;
                    invalidate();
                    spoken.focusMoved();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down && guide > 0 && screen != SHELF_EDIT) {   // the languages' step has Continue: → moves one there
                        if (e.getRepeatCount() == 0 && e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) guideTo(guide + 1);
                    } else if (down && screen == SHELF_EDIT) {
                        moveShelfApp(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                        invalidate();
                    } else if (down && (screen == HOME_SETTINGS || screen == REMOTE_KEYS)) {
                        adjust(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                        invalidate();
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (down) {
                        if (e.getRepeatCount() == 0) okDown = true;
                    } else {
                        if (okDown && !e.isCanceled() && spoken.keyClick()) activate();
                        okDown = false;
                    }
                    return true;
                case KeyEvent.KEYCODE_BACK:
                    if (screen == MAIN) return false;   // leaves the settings
                    if (down) {
                        if (e.getRepeatCount() == 0) backDown = true;
                    } else {
                        if (backDown && !e.isCanceled()) {
                            if (screen == SERVICES && signingIn >= 0) {   // back to the phone's page
                                openSetup();
                            } else if (guide > 0) {
                                guideTo(screen == PICKER && pickFor == PICK_CITY ? guide : guide - 1);   // the cities found: to the city's step
                            } else if (screen == SHELF_EDIT && editingLanguages || screen == PICKER && pickFor == PICK_REGION) {
                                backToSetting(moreRow0() + (editingLanguages ? 0 : 1));
                            } else if (screen == PICKER && (pickFor == PICK_CITY || pickFor == PICK_LANGUAGE)) {
                                focus = pickFor == PICK_CITY ? CITY_ROW : 0;
                                pickScroll = 0;   // both rows are on the list's first screen
                                screen = HOME_SETTINGS;
                            } else if (screen == PICKER) {
                                focus = pickFor - 1;
                                screen = REMOTE_KEYS;
                            } else {
                                focus = screen == HOME_SETTINGS ? 2 : screen == SHELF_EDIT ? (editingTop ? 4 : 3)
                                        : screen == REMOTE_KEYS ? 5 : screen == SERVICES ? 6 : 0;
                                closeSetup();
                                screen = MAIN;
                            }
                        }
                        backDown = false;
                    }
                    invalidate();
                    spoken.focusMoved();
                    return true;
                default:
                    return false;
            }
        }

        // MARK: - Home Settings and Remote Buttons

        private static final String[] UNITS = {"auto", "C", "F"}, THEMES = {"auto", "light", "dark"};
        /** Home Settings: language, temperature, theme, my photos, sounds, weather, city, quotes, then one row per coin. */
        private static final int PHOTOS_ROW = 3, CITY_ROW = 6, COIN_ROWS = 8;
        /** Home Settings rows on screen at once (what fits above the hints at 1080p); a longer list scrolls. */
        private static final int SETTINGS_VISIBLE = 10;

        private boolean dollar() {
            return "BRL".equalsIgnoreCase(Config.CURRENCY.trim());
        }

        private String[] settingLabels() {
            List<String> l = new ArrayList<>();
            l.add(Ui.tr("Language"));
            l.add(Ui.tr("Temperature"));
            l.add(Ui.tr("Theme"));
            l.add(Ui.tr("My Photos"));
            l.add(Ui.tr("Navigation sounds"));
            l.add(Ui.tr("Weather widget"));
            l.add(Ui.tr("City"));
            l.add(Ui.tr("Quotes widget"));
            l.add("Bitcoin");
            l.add("Ethereum");
            l.add("Solana");
            if (dollar()) l.add(Ui.tr("Dollar"));
            for (Tabs.Tab t : Tabs.offered()) l.add(Ui.trf("{name} tab", "name", t.name()));
            if (alertsRow() >= 0) l.add(Ui.tr("New episode alerts"));
            l.add(Ui.tr("Languages you watch"));
            l.add(Ui.tr("Country for streaming"));
            l.add(Ui.tr("Tell me about new versions"));
            l.add(Ui.tr("Go through the setup again"));
            return l.toArray(new String[0]);
        }

        /** The first of the tab rows (one per Tabs.offered(), after the coins): ← → turn a tab on or off, OK moves it up. */
        private int tabRow0() {
            return COIN_ROWS + 3 + (dollar() ? 1 : 0);
        }

        /** The new-episode alerts: after the tabs, with a TMDB key only (-1 without). */
        private int alertsRow() {
            return Recs.hasKey(getContext()) ? tabRow0() + Tabs.offered().size() : -1;
        }

        /** The last rows: the languages you watch, the country, new versions, the setup again. */
        private int moreRow0() {
            return tabRow0() + Tabs.offered().size() + (alertsRow() >= 0 ? 1 : 0);
        }

        /** Home Settings with the focus on this row. */
        private void backToSetting(int row) {
            editingLanguages = false;
            screen = HOME_SETTINGS;
            pickScroll = Math.max(0, row - rowCount() + 1);
            focus = row - pickScroll;
        }

        private void toggleTab(int i) {
            List<String> ids = Tabs.ids(Prefs.tabs());
            String id = Tabs.offered().get(i).id;
            if (!ids.remove(id)) ids.add(id);
            Prefs.setTabs(String.join(",", ids));
        }

        private void moveTabUp(int i) {
            List<String> ids = Tabs.ids(Prefs.tabs());
            Rows.moveUp(ids, Tabs.offered().get(i).id, Tabs.shown(ids));
            Prefs.setTabs(String.join(",", ids));
        }

        private String[] settingValues() {
            String[] labels = settingLabels();
            String[] v = new String[labels.length];
            String lang = Prefs.language();
            v[0] = lang.equals("auto") ? Ui.tr("Automatic") : Ui.languageName(lang);
            String unit = Prefs.temperature();
            v[1] = unit.equals("C") ? "°C" : unit.equals("F") ? "°F" : Ui.tr("unit|Automatic");
            String theme = Prefs.theme();
            v[2] = theme.equals("light") ? Ui.tr("Light") : theme.equals("dark") ? Ui.tr("Dark") : Ui.tr("Automatic");
            int photos = Photos.files(getContext()).size();
            v[PHOTOS_ROW] = photos == 0 ? Ui.tr("photos|None")
                    : Prefs.photos() ? Ui.plural("plural|one:{n} photo|other:{n} photos", photos) : Ui.tr("Off");
            v[4] = onOff(Prefs.sounds());
            v[5] = onOff(Prefs.weather());
            v[CITY_ROW] = !cityStatus.isEmpty() ? cityStatus : Prefs.city().isEmpty() ? "—" : Prefs.city();
            v[7] = onOff(Prefs.quotes());
            // No quotes widget, nowhere to show prices: the coins read as off (and stay locked) until it is back on.
            for (int i = COIN_ROWS; i < tabRow0(); i++) v[i] = onOff(Prefs.quotes() && Prefs.coin(i - COIN_ROWS));
            List<String> ids = Tabs.shown(Tabs.ids(Prefs.tabs()));
            List<Tabs.Tab> offered = Tabs.offered();
            if (alertsRow() >= 0) v[alertsRow()] = onOff(Prefs.newEpisodes());
            v[moreRow0()] = Ui.plural("plural|one:{n} language|other:{n} languages", Tabs.editable().size());
            v[moreRow0() + 1] = countryName(Prefs.region());
            v[moreRow0() + 2] = onOff(Prefs.updates());
            v[moreRow0() + 3] = "";
            for (int i = tabRow0(); i < tabRow0() + offered.size(); i++) {
                int at = ids.indexOf(offered.get(i - tabRow0()).id);
                v[i] = at < 0 ? Ui.tr("Off") : Ui.trf("On, {n} of {total}", "n", at + 1, "total", ids.size());
            }
            return v;
        }

        /** "auto", then English and every language with a catalogue. */
        private static String[] languageChoices() {
            String[] all = Ui.languages();
            String[] v = new String[all.length + 1];
            v[0] = "auto";
            System.arraycopy(all, 0, v, 1, all.length);
            return v;
        }

        private static String onOff(boolean on) {
            return on ? Ui.tr("On") : Ui.tr("Off");
        }

        private String[] keyLabels() {
            if (RemoteKeys.STEM_NETFLIX) return new String[] {Ui.tr("Netflix button")};
            if (RemoteKeys.KTC) return new String[] {Ui.tr("Tabii button")};
            if (RemoteKeys.XIAOMI) return new String[] {Ui.tr("Mi button"), Ui.tr("Okko button"), Ui.tr("VK button"),
                    Ui.tr("Rutube button"), Ui.tr("KION button"), Ui.tr("Wink button"), Ui.tr("IVI button")};
            if (RemoteKeys.SONY) return new String[] {Ui.tr("BRAVIA CORE button"),
                    Ui.tr("Netflix button"), Ui.tr("Disney+ button"),
                    Ui.tr("Prime Video button"), Ui.tr("YouTube button"),
                    Ui.tr("Crunchyroll button"), Ui.tr("Google Play button")};
            return new String[] {Ui.tr("Netflix button"), Ui.tr("YouTube button"),
                    Ui.tr("Prime Video button"), Ui.tr("TCL Channel button")};
        }

        private String[] keyValues() {
            String[] v = new String[Prefs.KEYS.length];
            for (int i = 0; i < v.length; i++) {
                int at = appPkgs.indexOf(Prefs.keyApp(Prefs.KEYS[i]));
                v[i] = at >= 0 ? appLabels.get(at) : Ui.tr("Not installed");
            }
            return v;
        }

        /** Installed TV apps, by name, after "Nothing": what a remote button can open. */
        private void loadApps() {
            List<String[]> found = new ArrayList<>();
            for (String[] app : HomeApps.launchable(getContext())) {
                if (!app[0].equals(getContext().getPackageName())) found.add(app);
            }
            Collections.sort(found, (a, b) -> a[1].toLowerCase(Locale.ROOT).compareTo(b[1].toLowerCase(Locale.ROOT)));
            appPkgs.clear();
            appLabels.clear();
            appPkgs.add("");
            // On Sony and Xiaomi, "nothing" leaves the key to the TV, which opens its usual app.
            appLabels.add(RemoteKeys.SONY ? Ui.tr("Sony default") : RemoteKeys.XIAOMI ? Ui.tr("Xiaomi default") : Ui.tr("Nothing"));
            // On Xiaomi the Mi button is the remote's Home button: it can open this home screen.
            if (RemoteKeys.XIAOMI) {
                appPkgs.add(HomeMode.PKG);
                appLabels.add("Free My TV");
            }
            for (String[] f : found) {
                appPkgs.add(f[0]);
                appLabels.add(f[1]);
            }
        }

        /** Changes the focused row's value one step (OK and → go forward, ← goes back). */
        private void adjust(int dir) {
            if (screen == REMOTE_KEYS) {
                int n = appPkgs.size();
                int at = appPkgs.indexOf(Prefs.keyApp(Prefs.KEYS[focus]));
                int next = at < 0 ? (dir > 0 ? 0 : n - 1) : (at + dir + n) % n;
                Prefs.setKeyApp(Prefs.KEYS[focus], appPkgs.get(next));
                return;
            }
            int row = pickScroll + focus;
            switch (row) {
                case 0: break;   // OK opens the language picker.
                case 1: {
                    int at = java.util.Arrays.asList(UNITS).indexOf(Prefs.temperature());
                    Prefs.setTemperature(UNITS[(at + dir + UNITS.length) % UNITS.length]);
                    break;
                }
                case 2: {
                    int at = java.util.Arrays.asList(THEMES).indexOf(Prefs.theme());
                    Prefs.setTheme(THEMES[(at + dir + THEMES.length) % THEMES.length]);
                    break;
                }
                case PHOTOS_ROW:
                    if (Photos.files(getContext()).isEmpty()) return;
                    Prefs.setPhotos(!Prefs.photos());
                    return;
                case 4: Prefs.setSounds(!Prefs.sounds()); break;
                case 5: Prefs.setWeather(!Prefs.weather()); break;
                case CITY_ROW: return;
                case 7: Prefs.setQuotes(!Prefs.quotes()); break;
                default:
                    if (row == alertsRow()) {
                        Prefs.setNewEpisodes(!Prefs.newEpisodes());
                        return;
                    }
                    if (row >= moreRow0()) {   // OK opens the others
                        if (row == moreRow0() + 2) {
                            Prefs.setUpdates(!Prefs.updates());
                            readUpdate();
                        }
                        return;
                    }
                    if (row >= tabRow0()) {
                        toggleTab(row - tabRow0());
                        break;
                    }
                    if (!Prefs.quotes()) return;
                    Prefs.setCoin(row - COIN_ROWS, !Prefs.coin(row - COIN_ROWS));
                    break;
            }
            HomeData.get(getContext()).settingsChanged();
        }

        private void askCity() {
            if (Ui.tr("Searching…").equals(cityStatus)) return;
            EditText field = new EditText(activity);
            field.setSingleLine(true);
            field.setHint(Ui.tr("Type the city's name"));
            field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.tr("City"))
                    .setView(field)
                    .setPositiveButton(Ui.tr("Search"), (d, which) -> searchCity(field.getText().toString()))
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .create();
            field.setOnEditorActionListener((v, action, event) -> {
                dialog.dismiss();
                searchCity(field.getText().toString());
                return true;
            });
            dialog.show();
        }

        // MARK: - My Photos (sent from a computer: tools/photos.py)

        /** OK on My Photos: asks, then deletes them all. */
        private void askRemovePhotos() {
            int n = Photos.files(getContext()).size();
            if (n == 0) return;
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.plural("plural|one:Remove {n} photo?|other:Remove {n} photos?", n))
                    .setPositiveButton(Ui.tr("Remove"), (d, which) -> {
                        Photos.removeAll(getContext());
                        invalidate();
                        spoken.focusMoved();
                    })
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();   // one stray OK keeps them
        }

        private void searchCity(String name) {
            if (name.trim().isEmpty()) return;
            cityStatus = Ui.tr("Searching…");
            invalidate();
            new Thread(() -> {
                List<String[]> found;
                String error;
                try {
                    found = HomeData.findCity(name);
                    error = found.isEmpty() ? Ui.tr("No city with that name.") : "";
                } catch (Exception e) {
                    found = new ArrayList<>();
                    error = Ui.trf("Couldn't search now: {error}", "error", e.getMessage());
                    AppLog.w("city search: " + e.getMessage());
                }
                List<String[]> result = found;
                String message = error;
                handler.post(() -> {
                    cityStatus = message;
                    if (guide == 2 && !message.isEmpty()) announceForAccessibility(message);
                    if (!result.isEmpty() && (screen == HOME_SETTINGS || guide == 2)) {
                        cities.clear();
                        cities.addAll(result);
                        openPicker(PICK_CITY);
                        spoken.focusMoved();
                    }
                    invalidate();
                    if (!message.isEmpty()) handler.postDelayed(() -> { cityStatus = ""; invalidate(); }, 4000);
                });
            }).start();
        }

        // MARK: - Connected Services (the phone's page: SetupServer, Services)

        private static final long SETUP_MS = 10 * 60_000L;
        private final boolean[] serviceOn = new boolean[Services.COUNT];
        private SetupServer setup;   // open only while this screen is in front
        private int setupTurn;       // which opening an answer from the background belongs to
        private android.graphics.Bitmap setupCode;
        private String setupAddress = "";
        private StaticLayout setupText;
        private final Paint pixels = new Paint();   // no filtering: the code's edges stay sharp
        private final Runnable setupEnd = () -> {
            closeSetup();
            setupSays(Ui.tr("The page closed after 10 minutes. Press OK to open it again."));
        };

        // Simkl and Jellyfin: connected here, with a code of their own, instead of on the phone's page.
        private SimklTv.SignIn simklSignIn;
        private int signingIn = -1;     // the one whose code is being asked for, is on screen, or just failed
        private String signInCode = "";   // on screen now
        private long signInUntil;
        private final List<StaticLayout> steps = new ArrayList<>();   // what it is for, then the three steps
        private String stepsFor = "";   // which service, in which language they were made
        private Paint bigCode, pill, stepNumber;
        private TextPaint stepText;

        private String simklState() {
            SimklSync.Status s = SimklTv.get(getContext()).status();
            if (s == null || s.state == Simkl.State.NONE) return Ui.tr("Not connected");
            if (s.state == Simkl.State.SIGN_IN_AGAIN) return Ui.tr("Connect it again");
            if (SimklTv.get(getContext()).busy() && s.synced == 0) return Ui.tr("Syncing…");
            if (s.error.equals(SimklSync.LIMIT)) return Ui.tr("Today's limit reached, goes on tomorrow");
            if (s.error.equals(SimklSync.OFFLINE)) return Ui.tr("Can't reach Simkl, will try again");
            if (!s.error.isEmpty()) return Ui.tr("Simkl had a problem, will try again");
            String on = s.synced == 0 ? Ui.tr("Connected") : Ui.trf("Synced {when}", "when", ago(s.synced));
            return s.waiting == 0 ? on : on + " · " + Ui.plural("plural|one:{n} to send|other:{n} to send", s.waiting);
        }

        private boolean byCode(int service) {
            return service == Services.SIMKL || (service == Services.JELLYFIN && !Keys.jellyfinUrl().isEmpty());
        }

        private void startSimkl() {
            closeSetup();
            signingIn = Services.SIMKL;
            setupSays(Ui.tr("Asking Simkl for a code…"));
            simklSignIn = SimklTv.get(getContext()).signIn(d -> showCode(d.userCode, d.link, d.expiresAt), why -> {
                if (why == null) {
                    serviceConnected();
                    openSetup();
                    return;
                }
                closeSetup();
                signingIn = Services.SIMKL;
                setupSays(why);
            });
        }

        private void startJellyfin() {
            closeSetup();
            signingIn = Services.JELLYFIN;
            final int turn = setupTurn;
            final Context c = getContext().getApplicationContext();
            setupSays(Ui.tr("Opening…"));
            new Thread(() -> {
                String error = Services.signInJellyfin(c, Keys.jellyfinUrl(), () -> handler.post(() -> {
                    serviceConnected();
                    if (turn == setupTurn && running && screen == SERVICES) openSetup();
                }));
                handler.post(() -> {
                    if (turn != setupTurn) return;
                    String code = Services.jellyfinCode();
                    if (error != null || code.isEmpty()) setupSays(error == null ? "" : error);
                    else showCode(code, Keys.jellyfinUrl() + "/web/#/quickconnect?code=" + code, System.currentTimeMillis() + SETUP_MS);   // Jellyfin's own page, the code filled in
                });
            }, "jellyfin-sign-in").start();
        }

        private void showCode(String code, String link, long until) {
            signInCode = code;
            signInUntil = until;
            try {
                setupCode = qrBitmap(link);
            } catch (IllegalArgumentException e) {   // longer than a code we can draw: typed, then
                setupCode = null;
            }
            setKeepScreenOn(true);
            StringBuilder said = new StringBuilder(code);
            for (String step : stepTexts(signingIn)) said.append(". ").append(step);
            announceForAccessibility(said);
            invalidate();
        }

        private static String[] stepTexts(int service) {
            boolean simkl = service == Services.SIMKL;
            return new String[] {Ui.trf("Scan the code with your phone's camera, or open {place} there.", "place", simkl ? "simkl.com/pin" : "Jellyfin → Quick Connect"),
                    simkl ? Ui.tr("Sign in with your own account. New to Simkl? It's free.") : Ui.tr("Sign in as yourself if it asks: the TV will show your library only."),
                    Ui.tr("Check that the code is the same, then allow it.")};
        }

        private void askSimkl() {
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Simkl").setMessage(simklState())
                    .setPositiveButton(Ui.tr("Sync now"), (d, which) -> SimklTv.get(getContext()).syncNow())
                    .setNeutralButton(Ui.tr("Disconnect"), (d, which) -> askDisconnect(Services.SIMKL))
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
        }

        private void readServices() {
            SimklTv.get(getContext()).refreshStatus();
            for (int i = 0; i < serviceOn.length; i++) serviceOn[i] = Services.connected(getContext(), i);
        }

        private String serviceState(int i) {
            if (i == Services.SIMKL) return simklState();
            if (!serviceOn[i]) return Ui.tr("Not connected");
            return i == Services.JELLYFIN && !Keys.jellyfinName().isEmpty() ? Ui.tr("Connected") + " · " + Keys.jellyfinName() : Ui.tr("Connected");
        }

        private void setupSays(String text) {
            setupText = StaticLayout.Builder.obtain(text, 0, text.length(), notice, Math.round(800 * k)).setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
                    .setLineSpacing(6 * k, 1).build();
            announceForAccessibility(text);
            invalidate();
        }

        /** Opens the page (its socket is made off the UI thread) and shows its address as a QR code, for ten minutes. */
        private void openSetup() {
            closeSetup();
            final int turn = setupTurn;
            final Context c = getContext().getApplicationContext();
            setupSays(Ui.tr("Opening…"));
            new Thread(() -> {
                SetupServer made = null;
                android.graphics.Bitmap code = null;
                boolean lan = false;
                try {
                    java.net.InetAddress at = Services.lan(c);
                    lan = at != null;
                    if (lan) {
                        made = new SetupServer(at, new Services(c, () -> handler.post(this::serviceConnected)));
                        code = qrBitmap(made.address());
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    AppLog.w("connected services: " + e.getClass().getSimpleName());
                    if (made != null) made.close();
                    made = null;
                }
                final SetupServer server = made;
                final android.graphics.Bitmap qr = code;
                final boolean network = lan;
                handler.post(() -> {
                    if (turn != setupTurn || !running || screen != SERVICES) {
                        if (server != null) server.close();
                        return;
                    }
                    if (server == null) {
                        setupSays(network ? Ui.tr("The page couldn't open. Press OK to try again.")
                                : Ui.tr("The TV isn't on a home network. Connect it to your Wi-Fi or router, then press OK."));
                        return;
                    }
                    setup = server;
                    setupCode = qr;
                    setupAddress = server.address();
                    setKeepScreenOn(true);
                    handler.postDelayed(setupEnd, SETUP_MS);
                    setupSays(Ui.tr("Scan it with your phone's camera, or type the address in its browser. The phone must be on the same network as the TV.")
                            + "\n" + Services.warning());
                });
            }, "setup-open").start();
        }

        private void closeSetup() {
            setupTurn++;
            if (simklSignIn != null) simklSignIn.cancel();
            simklSignIn = null;
            signingIn = -1;
            signInCode = "";
            handler.removeCallbacks(setupEnd);
            setKeepScreenOn(false);
            if (setup != null) setup.close();
            setup = null;
            setupCode = null;
            setupAddress = "";
        }

        /** One pixel per module, with the four light ones around that readers need. */
        private static android.graphics.Bitmap qrBitmap(String text) {
            boolean[][] m = Qr.encode(text);
            int n = m.length + 8;
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    boolean dark = y >= 4 && x >= 4 && y < n - 4 && x < n - 4 && m[y - 4][x - 4];
                    b.setPixel(x, y, dark ? 0xFF000000 : 0xFFFFFFFF);
                }
            }
            return b;
        }

        /** The phone just connected one: the row says so, and TalkBack too. */
        private void serviceConnected() {
            boolean[] before = serviceOn.clone();
            readServices();
            for (int i = 0; i < before.length; i++) {
                if (serviceOn[i] && !before[i]) announceForAccessibility(Services.name(i) + ", " + serviceState(i));
            }
            invalidate();
        }

        private void askDisconnect(int service) {
            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Ui.trf("Disconnect {name}?", "name", Services.name(service)))
                    .setPositiveButton(Ui.tr("Disconnect"), (d, which) -> {
                        final Context c = getContext().getApplicationContext();
                        new Thread(() -> {
                            try {
                                Services.disconnect(c, service);
                            } catch (java.io.IOException | RuntimeException e) {
                                AppLog.w("connected services: " + e.getClass().getSimpleName());
                            }
                            handler.post(() -> {
                                readServices();
                                invalidate();
                                announceForAccessibility(Services.name(service) + ", " + serviceState(service));
                            });
                        }).start();
                    })
                    .setNegativeButton(Ui.tr("Cancel"), null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();   // one stray OK keeps it
        }

        /** The left column: the sign-in with a code, or what the service in focus needs; for the others the phone's page. */
        private void drawServiceSide(Canvas c) {
            float cx = 500 * k;
            int s = signingIn >= 0 ? signingIn : focus;
            if (signingIn < 0 && !byCode(s)) {
                float y = 640 * k;
                if (setupCode != null) {
                    float bottom = drawCode(c, setupCode, 170 * k, 440 * k);
                    c.drawText(setupAddress, cx, bottom + 56 * k, subtitle);
                    y = bottom + 92 * k;
                } else {
                    Symbols.draw(getContext(), c, "sparkles", cx, 400 * k, 150 * k, 0xEBFFFFFF);
                }
                if (setupText != null) drawText(c, setupText, cx - setupText.getWidth() / 2f, y);
                return;
            }
            makeSteps(s);
            if (!signInCode.isEmpty()) {   // waiting for the phone
                c.drawText(Ui.trf("Connect {name}", "name", Services.name(s)), cx, 140 * k, title);
                float y = 190 * k;
                if (setupCode != null) y = drawCode(c, setupCode, 180 * k, 360 * k);
                c.drawText(signInCode, cx, y + 104 * k, bigCode);
                y = drawSteps(c, y + 150 * k);
                long left = Math.max(0, signInUntil - System.currentTimeMillis()) / 1000;
                String line = Ui.trf("It works for {time} more", "time", String.format(Ui.locale(), "%d:%02d", left / 60, left % 60));
                y = Math.max(y + 40 * k, 990 * k);
                c.drawText(line, cx, y, subtitle);
                spinner.setColor(0x99FFFFFF);
                Ui.spinner(c, cx - subtitle.measureText(line) / 2 - 34 * k, y - Ui.halfCap(subtitle), 11 * k, (System.nanoTime() / 1_000_000 % 100_000) / 1000f * 1.3f, spinner);
                if (left == 0 && signingIn == Services.JELLYFIN) handler.post(() -> {   // Simkl's sign-in says so itself
                    if (signInCode.isEmpty()) return;
                    closeSetup();
                    signingIn = Services.JELLYFIN;
                    setupSays(Ui.tr("The code has expired. Press OK for a new one."));
                });
                return;
            }
            boolean on = serviceOn[s];
            Symbols.draw(getContext(), c, on ? "check" : s == Services.SIMKL ? "sync" : "play", cx, 220 * k, 110 * k, on ? 0xFF30D158 : 0xEBFFFFFF);
            c.drawText(on ? Services.name(s) : Ui.trf("Connect {name}", "name", Services.name(s)), cx, 366 * k, title);
            if (on) {
                c.drawText(serviceState(s), cx, 416 * k, subtitle);
                return;
            }
            StaticLayout what = steps.get(0);
            drawText(c, what, cx - what.getWidth() / 2f, 396 * k);
            float y = (396 + 44) * k + what.getHeight();
            y = drawSteps(c, y) + 34 * k;
            if (signingIn >= 0) {   // asking for the code, or why there is none
                if (setupText != null) drawText(c, setupText, cx - setupText.getWidth() / 2f, y);
                return;
            }
            String press = Ui.tr("Press OK to get a code");
            float half = pill.measureText(press) / 2 + 40 * k;
            tmp.set(cx - half, y, cx + half, y + 72 * k);
            white.setAlpha(255);
            c.drawRoundRect(tmp, 36 * k, 36 * k, white);
            c.drawText(press, cx, tmp.centerY() + Ui.halfCap(pill), pill);
        }

        /** The service's texts as paragraphs, made when the service or the language changes. */
        private void makeSteps(int service) {
            String key = service + Ui.language;
            if (key.equals(stepsFor)) return;
            stepsFor = key;
            steps.clear();
            String what = service == Services.SIMKL ? Ui.tr("Watched history synced with Simkl · simkl.com") : Services.jellyfinWhat();
            steps.add(StaticLayout.Builder.obtain(what, 0, what.length(), notice, Math.round(760 * k)).setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
                    .setLineSpacing(4 * k, 1).build());
            for (String t : stepTexts(service)) steps.add(StaticLayout.Builder.obtain(t, 0, t.length(), stepText, Math.round(660 * k)).setLineSpacing(4 * k, 1).build());
        }

        /** 1, 2, 3 in circles, each with its text; returns their foot. */
        private float drawSteps(Canvas c, float y) {
            for (int i = 1; i < steps.size(); i++) {
                StaticLayout step = steps.get(i);
                float r = 19 * k, x = 170 * k, mid = y + step.getLineBaseline(0) - Ui.halfCap(stepText);
                white.setAlpha(0x2E);
                c.drawCircle(x, mid, r, white);
                white.setAlpha(255);
                c.drawText(String.valueOf(i), x, mid + Ui.halfCap(stepNumber), stepNumber);
                drawText(c, step, 210 * k, y);
                y += step.getHeight() + 20 * k;
            }
            return y;
        }

        private static void drawText(Canvas c, StaticLayout t, float x, float y) {
            c.save();
            c.translate(x, y);
            t.draw(c);
            c.restore();
        }

        private void drawServices(Canvas c) {
            drawServiceSide(c);
            c.drawText(Ui.tr("Connected Services"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, listTitle);
            drawGuideStep(c);
            for (int i = 0; i < Services.COUNT; i++) {
                float top = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, top, LIST_R * k, top + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(blend(0xF2FFFFFF, INK, f));
                rowValue.setColor(blend(serviceOn[i] ? 0xFFFFFFFF : 0x8CFFFFFF, serviceOn[i] ? INK : 0x8C1C1C1E, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                c.drawText(Services.name(i), rowRect.left + 30 * k, base, rowLabel);
                String state = serviceState(i);
                c.drawText(state, rowRect.right - 30 * k, base, rowValue);
                if (serviceOn[i]) Symbols.draw(getContext(), c, "check", rowRect.right - 30 * k - rowValue.measureText(state) - 24 * k, rowRect.centerY(), 26 * k, 0xFF30D158);
            }
            if (guide > 0) {
                float top = (LIST_TOP + 20 + Services.COUNT * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, top, LIST_R * k, top + LIST_ROW_H * k);
                rowLabel.setColor(blend(0xF2FFFFFF, INK, drawRowBackground(c, Services.COUNT)));
                c.drawText(Ui.tr("Finish"), rowRect.left + 30 * k, rowRect.centerY() + Ui.halfCap(rowLabel), rowLabel);
            }
            float hy = (LIST_TOP + 20 + rowCount() * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            if (guide > 0) {
                if (guideText == null) {
                    String text = Ui.tr("TMDB is a free film database: your own key from it brings the picks, their pictures and search. Everything else is optional, and Connected Services has it all later.");
                    guideText = StaticLayout.Builder.obtain(text, 0, text.length(), notice, Math.round(780 * k)).setLineSpacing(4 * k, 1).build();
                }
                c.save();
                c.translate(LIST_X * k + 30 * k, hy - 22 * k);
                guideText.draw(c);
                c.restore();
            } else {
                drawHint(c, Ui.tr("Watched history synced with Simkl · simkl.com"), LIST_X * k + 30 * k, hy + 40 * k, rowSubHint());
                if (byCode(focus) && (focus == Services.SIMKL || !serviceOn[focus])) drawHint(c, serviceOn[focus] ? Ui.tr("OK syncs now or disconnects it.") : Ui.tr("OK connects it, with a code for your phone."), LIST_X * k + 30 * k, hy, rowSubHint());
                else if (setup != null) drawHint(c, serviceOn[focus] ? Ui.tr("OK disconnects it. To change it, use the page on your phone.") : Ui.tr("Connect it from the page on your phone."), LIST_X * k + 30 * k, hy, rowSubHint());
            }
        }

        /** A QR code in the left column, about `wide` px; returns its foot. */
        private float drawCode(Canvas c, android.graphics.Bitmap code, float top, float wide) {
            int side = Math.max(1, Math.round(wide) / code.getWidth()) * code.getWidth();   // whole pixels per module
            tmp.set(Math.round(500 * k - side / 2f), Math.round(top), 0, 0);
            tmp.right = tmp.left + side;
            tmp.bottom = tmp.top + side;
            c.drawBitmap(code, null, tmp, pixels);
            return tmp.bottom;
        }

        // MARK: - The first setup, and a newer version

        private StaticLayout guideText;   // what TMDB is, under the last step's list

        /** Opens a step of the setup; before the first and past the last it is over, for good (Home Settings starts it again). */
        void guideTo(int step) {
            closeSetup();
            editingLanguages = editingTop = false;
            guide = step;
            guideText = null;   // in the language just picked
            pickScroll = focus = 0;
            if (step < 1 || step > GUIDE_STEPS) {
                guide = 0;
                Prefs.setupDone();
                screen = MAIN;   // on Home Screen: the switch is what comes next
            } else if (step == 4) {
                openLanguages();
            } else if (step == 5) {
                screen = SERVICES;
                readServices();
                if (running) openSetup();
            } else {
                openPicker(step == 1 ? PICK_LANGUAGE : step == 2 ? PICK_PLACE : PICK_REGION);
            }
            for (Spring s : pop) s.snap(0);
            invalidate();
            if (guide > 0) announceForAccessibility(guideStep());
            spoken.focusMoved();
        }

        private String guideStep() {
            return Ui.trf("Setup, step {n} of {total}", "n", guide, "total", GUIDE_STEPS);
        }

        private void drawGuideStep(Canvas c) {
            if (guide > 0) c.drawText(guideStep(), LIST_X * k + 30 * k, (LIST_TOP - 74) * k, rowSubHint());
        }

        /** The main menu, where the newer version's code is; a setup under way stays. */
        void showUpdate() {
            if (guide > 0) return;
            closeSetup();
            editingLanguages = false;
            screen = MAIN;
            focus = 0;
            invalidate();
        }

        /** Every poll: asks for the newest version when it is time, and makes its code once. */
        private void readUpdate() {
            final Context c = getContext().getApplicationContext();
            Updates.check(c);
            String now = Updates.available(c);
            if (now.equals(update)) return;
            update = now;
            updateCode = now.isEmpty() ? null : qrBitmap(Updates.PAGE);
            if (!now.isEmpty()) announceForAccessibility(Ui.trf("Free My TV {version} is out", "version", now));
        }

        /** The countries TMDB knows streaming services for. */
        private static final String[] COUNTRIES = ("AD AE AG AL AO AR AT AU AZ BA BB BE BF BG BH BM BO BR BS BY BZ CA CD CH CI CL CM CO CR CU CV CY CZ DE DK DO DZ"
                + " EC EE EG ES FI FJ FR GB GF GG GH GI GQ GR GT GY HK HN HR HU ID IE IL IN IQ IS IT JM JO JP KE KR KW LB LC LI LT LU LV LY MA MC MD ME MG"
                + " MK ML MT MU MW MX MY MZ NE NG NI NL NO NZ OM PA PE PF PG PH PK PL PS PT PY QA RO RS RU SA SC SE SG SI SK SM SN SV TC TD TH TN TR TT TW"
                + " TZ UA UG US UY VA VE XK YE ZA ZM ZW").split(" ");
        private final List<String> countries = new ArrayList<>();   // the picker's, by name

        private static String countryName(String code) {
            return new Locale("", code).getDisplayCountry(Ui.locale());
        }

        private void openLanguages() {
            editingLanguages = true;
            shelfOrder.clear();
            shelfOrder.addAll(Tabs.editable());
            List<String[]> all = new ArrayList<>();
            for (String code : Languages.codes()) all.add(new String[] {code, Ui.contentLanguage(code)});
            java.text.Collator names = java.text.Collator.getInstance(Ui.locale());
            Collections.sort(all, (a, b) -> names.compare(a[1], b[1]));
            rebuildShelfRows(all);
            pickScroll = 0;
            focus = guide > 0 ? 1 : 0;   // under Continue
            screen = SHELF_EDIT;
        }

        private int maxLanguages() {
            return HomeApps.lowRam(getContext()) ? Languages.MAX_LOW_RAM : Languages.MAX;
        }

        private Paint rowSubHint() {
            rowSub.setColor(0x8CFFFFFF);
            return rowSub;
        }

        private boolean scrolling() {
            return screen == PICKER || screen == SHELF_EDIT || screen == HOME_SETTINGS;
        }

        private int listSize() {
            return screen == SHELF_EDIT ? shelfRows.size() : screen == HOME_SETTINGS ? settingLabels().length : pickLabels.size();
        }

        // MARK: - Shelf editor

        private void openShelfEditor(boolean top) {
            editingTop = top;
            editingLanguages = false;
            shelfOrder.clear();
            if (top) {
                shelfOrder.addAll(HomeApps.topButtonKeys());
                rebuildShelfRows(HomeApps.topCandidates());
            } else {
                // Only the apps the shelf shows: one that was uninstalled would hold a place (and count toward the
                // limit) without a row to take it off.
                PackageManager pm = getContext().getPackageManager();
                for (String pkg : HomeApps.shelfPackages(getContext())) if (HomeApps.installed(pm, pkg) != null) shelfOrder.add(pkg);
                rebuildShelfRows(HomeApps.shelfCandidates(getContext()));
            }
            pickScroll = 0;
            focus = 0;
            screen = SHELF_EDIT;
        }

        /** Selected apps first, in shelf order, then the rest in the order they came. */
        private void rebuildShelfRows(List<String[]> candidates) {
            shelfRows.clear();
            if (editingLanguages && guide > 0) shelfRows.add(new String[] {"", Ui.tr("Continue")});
            for (String pkg : shelfOrder) {
                for (String[] cand : candidates) if (cand[0].equals(pkg)) { shelfRows.add(cand); break; }
            }
            for (String[] cand : candidates) if (!cand[0].isEmpty() && !shelfOrder.contains(cand[0])) shelfRows.add(cand);
        }

        /** Same rows after a change: keeps the focus on the app that was focused. */
        private void refreshShelfRows(String focusedPkg) {
            List<String[]> all = new ArrayList<>(shelfRows);
            rebuildShelfRows(all);
            for (int i = 0; i < shelfRows.size(); i++) {
                if (!shelfRows.get(i)[0].equals(focusedPkg)) continue;
                int visible = rowCount();
                if (i < pickScroll) pickScroll = i;
                else if (i >= pickScroll + visible) pickScroll = i - visible + 1;
                focus = i - pickScroll;
                break;
            }
            if (editingLanguages) Prefs.setContentLanguages(new ArrayList<>(shelfOrder));
            else if (editingTop) Prefs.setTopButtons(shelfOrder); else Prefs.setShelf(shelfOrder);
        }

        /** OK: puts the app on the shelf (at the end) or takes it off. */
        private void toggleShelfApp() {
            String pkg = shelfRows.get(pickScroll + focus)[0];
            if (pkg.isEmpty()) {
                guideTo(guide + 1);
                return;
            }
            if (editingLanguages && (shelfOrder.contains(pkg) ? shelfOrder.size() == 1 : shelfOrder.size() >= maxLanguages())) return;   // one stays
            if (shelfOrder.contains(pkg)) shelfOrder.remove(pkg);
            else if (editingLanguages) shelfOrder.add(pkg);
            else if (editingTop || shelfOrder.size() < HomeApps.maxShelf(getContext())) shelfOrder.add(pkg);   // three buttons: no limit to reach
            else return;
            refreshShelfRows(pkg);
        }

        /** ← → : moves a shelf app one place earlier or later. */
        private void moveShelfApp(int dir) {
            String pkg = shelfRows.get(pickScroll + focus)[0];
            int at = shelfOrder.indexOf(pkg), to = at + dir;
            if (at < 0 || to < 0 || to >= shelfOrder.size()) return;
            shelfOrder.remove(at);
            shelfOrder.add(to, pkg);
            refreshShelfRows(pkg);
        }

        private void drawShelfEditor(Canvas c) {
            Paint heading = Ui.text(Ui.displaySemibold, 34 * k, 0xFFFFFFFF);
            c.drawText(editingLanguages ? Ui.tr("Languages you watch") : editingTop ? Ui.tr("Top Buttons") : Ui.tr("Shelf"), LIST_X * k + 30 * k, (LIST_TOP - 24) * k, heading);
            int rows = rowCount();
            for (int i = 0; i < rows; i++) {
                String[] app = shelfRows.get(pickScroll + i);
                boolean go = app[0].isEmpty();   // the setup's Continue
                int place = shelfOrder.indexOf(app[0]);
                float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(blend(place >= 0 || go ? 0xF2FFFFFF : 0x80FFFFFF, place >= 0 || go ? INK : 0x801C1C1E, f));
                rowValue.setColor(blend(0xB3FFFFFF, 0xB31C1C1E, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                c.drawText(TextUtils.ellipsize(app[1], new TextPaint(rowLabel), 520 * k, TextUtils.TruncateAt.END).toString(), rowRect.left + 30 * k, base, rowLabel);
                float right = rowRect.right - 30 * k;
                if (place >= 0) {
                    // On the shelf: a check, as in the pickers, after its place.
                    float cw = Symbols.width(getContext(), "check", 26 * k);
                    Symbols.draw(getContext(), c, "check", right - cw / 2, rowRect.centerY(), 26 * k, blend(0xFFFFFFFF, INK, f));
                    right -= cw + 16 * k;
                }
                if (!go) c.drawText(place >= 0 ? "#" + (place + 1) : Ui.tr("shelf|Off"), right, base, rowValue);
            }
            drawGuideStep(c);
            Paint hint = Ui.text(Ui.regular, 23 * k, 0x8CFFFFFF);
            float hy = (LIST_TOP + 20 + rows * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            if (editingLanguages) {
                drawHint(c, Ui.trf("OK adds or removes a language (up to {n}). ← → change the order.", "n", maxLanguages()), LIST_X * k + 30 * k, hy, hint);
                drawHint(c, Ui.tr("Each gets a tab, once TMDB is connected."), LIST_X * k + 30 * k, hy + 38 * k, hint);
                return;
            }
            if (!editingTop && HomeApps.lowRam(getContext())) {
                drawHint(c, Ui.tr("This TV has little memory, so the shelf holds fewer apps."), LIST_X * k + 30 * k, hy + 38 * k, hint);
            }
            drawHint(c, editingTop ? Ui.tr("OK adds or removes a button. ← → change the order.")
                    : HomeApps.maxShelf(getContext()) == Integer.MAX_VALUE ? Ui.tr("OK adds or removes an app. ← → change the order.")
                    : Ui.trf("OK adds or removes (up to {n}). ← → change the order.", "n", HomeApps.maxShelf(getContext())),
                    LIST_X * k + 30 * k, hy, hint);
        }

        private void openPicker(int which) {
            pickFor = which;
            pickLabels.clear();
            if (which == PICK_CITY) {
                for (String[] city : cities) pickLabels.add(city[0]);
                pickCurrent = -1;
            } else if (which == PICK_LANGUAGE) {
                String[] choices = languageChoices();
                for (String code : choices) {
                    pickLabels.add(code.equals("auto") ? Ui.tr("Automatic") : Ui.languageName(code));
                }
                pickCurrent = java.util.Arrays.asList(choices).indexOf(Prefs.language());
            } else if (which == PICK_PLACE) {
                pickLabels.add(Prefs.city().isEmpty() ? Ui.tr("Not set") : Prefs.city());
                pickLabels.add(Ui.tr("Search for another city"));
                pickCurrent = 0;
            } else if (which == PICK_REGION) {
                countries.clear();
                Collections.addAll(countries, COUNTRIES);
                if (!countries.contains(Prefs.region())) countries.add(Prefs.region());
                java.text.Collator names = java.text.Collator.getInstance(Ui.locale());
                Collections.sort(countries, (a, b) -> names.compare(countryName(a), countryName(b)));
                for (String code : countries) pickLabels.add(countryName(code));
                pickCurrent = countries.indexOf(Prefs.region());
            } else {
                pickLabels.addAll(appLabels);
                pickCurrent = appPkgs.indexOf(Prefs.keyApp(Prefs.KEYS[which - 1]));
            }
            int visible = Math.min(PICK_VISIBLE, pickLabels.size());
            int at = Math.max(0, pickCurrent);
            pickScroll = Math.max(0, Math.min(at - 3, pickLabels.size() - visible));
            focus = at - pickScroll;
            screen = PICKER;
        }

        /** A long list (the apps): nine rows at a time, the one in use checked. */
        private void drawPicker(Canvas c) {
            Paint heading = Ui.text(Ui.displaySemibold, 34 * k, 0xFFFFFFFF);
            String title = pickFor == PICK_CITY || pickFor == PICK_PLACE ? Ui.tr("City") : pickFor == PICK_REGION ? Ui.tr("Country for streaming")
                    : pickFor == PICK_LANGUAGE ? Ui.tr("Language") : keyLabels()[pickFor - 1];
            c.drawText(title, LIST_X * k + 30 * k, (LIST_TOP - 24) * k, heading);
            int rows = rowCount();
            for (int i = 0; i < rows; i++) {
                int at = pickScroll + i;
                float y = (LIST_TOP + 20 + i * (LIST_ROW_H + LIST_ROW_GAP)) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(blend(0xF2FFFFFF, INK, f));
                c.drawText(pickLabels.get(at), rowRect.left + 30 * k, rowRect.centerY() + Ui.halfCap(rowLabel), rowLabel);
                if (at == pickCurrent) {
                    float cw = Symbols.width(getContext(), "check", 26 * k);
                    Symbols.draw(getContext(), c, "check", rowRect.right - 30 * k - cw / 2, rowRect.centerY(), 26 * k, blend(0xFFFFFFFF, INK, f));
                }
            }
            Paint hint = Ui.text(Ui.regular, 23 * k, 0x8CFFFFFF);
            float hy = (LIST_TOP + 20 + rows * (LIST_ROW_H + LIST_ROW_GAP) + 36) * k;
            drawGuideStep(c);
            String help = pickFor == PICK_PLACE ? !cityStatus.isEmpty() ? cityStatus : Ui.tr("For the weather, and the sunset that turns the home screen dark.")
                    : (pickScroll + focus + 1) + " / " + pickLabels.size() + "  ·  " + (guide > 0 ? Ui.tr("OK picks and goes on, → skips.") : Ui.tr("OK picks, Back cancels."));
            drawHint(c, help, LIST_X * k + 30 * k, hy, hint);
            if (pickFor == PICK_PLACE) drawHint(c, Ui.tr("OK picks and goes on, → skips."), LIST_X * k + 30 * k, hy + 38 * k, hint);
        }

        private void drawList(Canvas c) {
            boolean keys = screen == REMOTE_KEYS;
            String[] labels = keys ? keyLabels() : settingLabels();
            String[] values = keys ? keyValues() : settingValues();
            Paint heading = Ui.text(Ui.displaySemibold, 34 * k, 0xFFFFFFFF);
            c.drawText(keys ? Ui.tr("Remote Buttons") : Ui.tr("Home Settings"),
                    LIST_X * k + 30 * k, (LIST_TOP - 24) * k, heading);
            float pitch = LIST_ROW_H + LIST_ROW_GAP;
            int rows = keys ? labels.length : rowCount(), from = keys ? 0 : pickScroll;
            for (int i = 0; i < rows; i++) {
                float y = (LIST_TOP + 20 + i * pitch) * k;
                rowRect.set(LIST_X * k, y, LIST_R * k, y + LIST_ROW_H * k);
                float f = drawRowBackground(c, i);
                rowLabel.setColor(blend(0xF2FFFFFF, INK, f));
                boolean locked = !keys && from + i >= COIN_ROWS && from + i < tabRow0() && !Prefs.quotes();
                rowValue.setColor(blend(locked ? 0x59FFFFFF : 0xB3FFFFFF, locked ? 0x591C1C1E : 0xB31C1C1E, f));
                if (locked) rowLabel.setColor(blend(0x73FFFFFF, 0x731C1C1E, f));
                float base = rowRect.centerY() + Ui.halfCap(rowLabel);
                c.drawText(labels[from + i], rowRect.left + 30 * k, base, rowLabel);
                c.drawText(values[from + i], rowRect.right - 30 * k, base, rowValue);
            }
            Paint hint = Ui.text(Ui.regular, 23 * k, 0x8CFFFFFF);
            float hy = (LIST_TOP + 20 + rows * pitch + 36) * k;
            // A list longer than the screen says where we are in it, as the app picker does.
            String where = rows < labels.length ? (from + focus + 1) + " / " + labels.length + "  ·  " : "";
            drawHint(c, where + (!keys && from + focus == PHOTOS_ROW ? (Photos.files(getContext()).isEmpty()
                    ? Ui.tr("Send them from a computer: see “Your own photos” in the README.")
                    : Ui.tr("OK removes them; the arrows turn them on or off."))
                    : Ui.tr("OK or the arrows change the value.")), LIST_X * k + 30 * k, hy, hint);
            if (keys) {
                drawHint(c, RemoteKeys.VESTEL ? Ui.tr("YouTube, Prime Video and Google Play: the TV itself controls those buttons.")
                        : RemoteKeys.KTC ? Ui.tr("Netflix, YouTube and Prime Video: the TV itself controls those buttons.")
                        : RemoteKeys.SONY ? Ui.tr("Sony default: the button opens what it always did.")
                        : RemoteKeys.FORMOVIE ? Ui.tr("The other buttons: the TV itself controls them.")
                        : RemoteKeys.XIAOMI ? Ui.tr("Xiaomi default: the button opens what it always did.")
                        : RemoteKeys.supported() ? Ui.tr("Disney and Globoplay: the TV itself controls those buttons.")
                        : Ui.tr("TCL remote buttons: on this TV they work as always."), LIST_X * k + 30 * k, hy + 38 * k, hint);
            }
        }

        private void activate() {
            Context c = getContext();
            if (screen == HOME_CHOICE) {
                boolean wantFree = focus == 0;
                boolean already = wantFree ? freeActive() : HomeMode.ORIGINAL.equals(state.optString("mode", HomeMode.ORIGINAL));
                if (!already && !busy()) {
                    HomeMode.request(c, wantFree ? HomeMode.FREE : HomeMode.ORIGINAL);
                    pendingAt = SystemClock.uptimeMillis();
                }
                screen = MAIN;
                focus = 0;
            } else if (screen == PICKER && pickFor == PICK_CITY) {
                String[] city = cities.get(pickScroll + focus);
                Prefs.setCity(city[1], city[2], city[3]);
                HomeData.get(c).settingsChanged();
                if (guide > 0) {
                    guideTo(guide + 1);
                    return;
                }
                focus = CITY_ROW;
                pickScroll = 0;
                screen = HOME_SETTINGS;
            } else if (screen == PICKER && pickFor == PICK_LANGUAGE) {
                Prefs.setLanguage(languageChoices()[pickScroll + focus]);
                if (guide > 0) {
                    guideTo(guide + 1);
                    return;
                }
                focus = 0;
                pickScroll = 0;
                screen = HOME_SETTINGS;
            } else if (screen == PICKER && pickFor == PICK_PLACE) {
                if (focus == 1) {
                    askCity();
                    return;
                }
                if (!Prefs.city().isEmpty()) Prefs.setCity(Prefs.city(), Prefs.latitude(), Prefs.longitude());   // it stays when the TV's time zone changes
                guideTo(guide + 1);
                return;
            } else if (screen == PICKER && pickFor == PICK_REGION) {
                Prefs.setRegion(countries.get(pickScroll + focus));
                if (guide > 0) {
                    guideTo(guide + 1);
                    return;
                }
                backToSetting(moreRow0() + 1);
            } else if (screen == PICKER) {
                int at = pickScroll + focus;
                Prefs.setKeyApp(Prefs.KEYS[pickFor - 1], appPkgs.get(at));
                focus = pickFor - 1;
                screen = REMOTE_KEYS;
            } else if (screen == SHELF_EDIT) {
                toggleShelfApp();
                invalidate();
                return;
            } else if (screen == SERVICES && focus == Services.COUNT) {
                guideTo(guide + 1);
                return;
            } else if (screen == SERVICES && focus == Services.SIMKL) {
                if (serviceOn[focus]) askSimkl();
                else if (signInCode.isEmpty()) startSimkl();
                return;
            } else if (screen == SERVICES && focus == Services.JELLYFIN && !serviceOn[focus] && byCode(focus)) {
                if (signInCode.isEmpty()) startJellyfin();
                return;
            } else if (screen == SERVICES) {
                if (setup == null) openSetup();
                else if (serviceOn[focus]) askDisconnect(focus);
                return;
            } else if (screen == REMOTE_KEYS) {
                openPicker(focus + 1);
            } else if (screen == HOME_SETTINGS && pickScroll + focus == 0) {
                openPicker(PICK_LANGUAGE);
            } else if (screen == HOME_SETTINGS && pickScroll + focus == CITY_ROW) {
                askCity();
                return;
            } else if (screen == HOME_SETTINGS && pickScroll + focus >= tabRow0() && pickScroll + focus < tabRow0() + Tabs.offered().size()) {
                moveTabUp(pickScroll + focus - tabRow0());
                invalidate();
                return;
            } else if (screen == HOME_SETTINGS && pickScroll + focus == moreRow0()) {
                openLanguages();
            } else if (screen == HOME_SETTINGS && pickScroll + focus == moreRow0() + 1) {
                openPicker(PICK_REGION);
            } else if (screen == HOME_SETTINGS && pickScroll + focus == moreRow0() + 3) {
                guideTo(1);
                return;
            } else if (screen == HOME_SETTINGS && pickScroll + focus == PHOTOS_ROW) {
                askRemovePhotos();
                return;
            } else if (screen == HOME_SETTINGS) {
                adjust(1);
                invalidate();
                return;
            } else if (focus == 0) {
                if (busy()) return;
                screen = HOME_CHOICE;
                focus = freeActive() ? 0 : 1;
            } else if (focus == 1) {
                pause();
                activity.showPreview();
            } else if (focus == 2) {
                screen = HOME_SETTINGS;
                focus = 0;
                pickScroll = 0;
            } else if (focus == 3) {
                openShelfEditor(false);
            } else if (focus == 4) {
                openShelfEditor(true);
            } else if (focus == 5) {
                HomeMode.ensureRemoteService(c, 0);   // the buttons work from inside other apps through this service
                loadApps();
                screen = REMOTE_KEYS;
                focus = 0;
            } else if (focus == 6) {
                screen = SERVICES;
                focus = 0;
                readServices();
                openSetup();
            } else if (focus == 7) {
                activity.startActivity(new Intent(activity, ProfilesActivity.class).putExtra(ProfilesActivity.MANAGE, true));
                return;
            } else {
                activity.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            for (Spring s : pop) s.snap(0);
            invalidate();
            spoken.focusMoved();
        }
    }
}
