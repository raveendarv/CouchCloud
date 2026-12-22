package io.freemytv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Who's watching, and the profiles' own page: names, colors, kids mode and its PIN (Household has the rules, People the
 * switch). Plain Android views, so the remote and TalkBack work by themselves. Leaving it closes it: the PIN given here
 * counts only while it is on screen.
 */
public class ProfilesActivity extends Activity {
    static final String MANAGE = "manage";   // the extra: starts on the profiles' list, not on the choice
    private static final int DARK = 0xFF10131F, WHITE = 0xFFF5F5F7, INK = 0xFF1C1C1E, DIM = 0xB3FFFFFF;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();   // the file, and the PIN's slow hash
    private float k = 1;
    private Runnable back;           // where Back goes; null: out
    private boolean proved, switching, busy;
    private Consumer<Character> digit;   // the PIN page's: the remote's number keys too
    private LinearLayout page;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Watchdog.install(this);
        Ui.init(this);
        k = getResources().getDisplayMetrics().widthPixels / 1920f;
        if (getIntent().getBooleanExtra(MANAGE, false)) openManage(); else choose();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (busy || switching) return;
        setIntent(intent);
        if (intent.getBooleanExtra(MANAGE, false)) openManage(); else choose();
    }

    @Override public void onBackPressed() {
        if (busy) return;
        if (back != null) back.run(); else finish();
    }

    @Override protected void onStop() {
        super.onStop();
        handler.removeCallbacksAndMessages(null);
        finish();
        // This kids' profile was changed while it is at the TV: the home screen starts again with its new rules.
        if (!switching && People.stale(this)) switchTo(People.now(this).active);
    }

    @Override protected void onDestroy() {
        io.shutdown();   // what was asked for is still done
        super.onDestroy();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        int n = code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9 ? code - KeyEvent.KEYCODE_0
                : code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9 ? code - KeyEvent.KEYCODE_NUMPAD_0 : -1;
        if (n >= 0 && digit != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) digit.accept((char) ('0' + n));
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // MARK: - Pages

    private void start(String title, String text, Runnable backTo) {
        handler.removeCallbacksAndMessages(null);
        digit = null;
        back = backTo;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setPadding(px(200), px(70), px(200), px(70));
        TextView t = text(title, 50, WHITE);
        t.setTypeface(Ui.displaySemibold);
        page.addView(t);
        if (!text.isEmpty()) page.addView(text(text, 26, DIM));
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(DARK);
        scroll.setFillViewport(true);
        scroll.addView(page);
        setContentView(scroll);
        scroll.announceForAccessibility(title + ". " + text);
    }

    private int px(float at1080) { return Math.round(at1080 * k); }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * k);
        t.setTypeface(Ui.regular);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 0, 0, px(24));
        return t;
    }

    /** A button in the settings' look: white while it has the focus. */
    private Button button(String label, int color, float radius, Runnable act) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTypeface(Ui.medium);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 30 * k);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radius * k);
        b.setBackground(bg);
        View.OnFocusChangeListener look = (v, on) -> {
            bg.setColor(on ? WHITE : color);
            b.setTextColor(on ? INK : WHITE);
            v.setScaleX(on ? 1.03f : 1);
            v.setScaleY(on ? 1.03f : 1);
        };
        look.onFocusChange(b, false);
        b.setOnFocusChangeListener(look);
        b.setOnClickListener(v -> { if (!busy && !switching) act.run(); });
        return b;
    }

    private Button row(String label, String value, Runnable act) {
        Button b = button(value.isEmpty() ? label : label + "  ·  " + value, 0x1FFFFFFF, 18, act);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(px(34), 0, px(34), 0);
        b.setMaxLines(1);   // a long language: smaller, not cut
        b.setAutoSizeTextTypeUniformWithConfiguration(Math.max(1, px(16)), px(30), 1, TypedValue.COMPLEX_UNIT_PX);
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(px(1000), px(72));
        at.bottomMargin = px(10);
        page.addView(b, at);
        return b;
    }

    private void note(String s) {
        TextView t = text(s, 23, 0x99FFFFFF);
        t.setPadding(0, px(14), 0, 0);
        t.setMaxWidth(px(1100));
        page.addView(t);
    }

    /** Changes the household in the background, then goes on here. */
    private void save(Consumer<Household> change, Runnable then) {
        busy = true;
        io.execute(() -> {
            String error = null;
            try {
                People.edit(getApplicationContext(), true, change);
            } catch (IOException | RuntimeException e) {
                AppLog.w("profiles: " + e.getClass().getSimpleName());
                error = Ui.tr("The TV couldn't save that.");
            }
            final String said = error;
            handler.post(() -> {
                busy = false;
                if (said != null) say(said); else then.run();
            });
        });
    }

    private void say(String s) {
        if (isFinishing()) return;   // left meanwhile: a dialog without its screen crashes
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setMessage(s).setPositiveButton(android.R.string.ok, null).show();
    }

    // MARK: - Who's watching

    private void choose() {
        Household h = People.now(this);
        start(Ui.tr("Who's watching?"), "", null);
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER);
        line.setClipChildren(false);
        page.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(480)));
        Button now = null;
        for (Household.Person p : h.people) {
            String name = People.name(p);
            LinearLayout one = new LinearLayout(this);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER_HORIZONTAL);
            one.setClipChildren(false);   // the focused circle grows a little
            Button b = button(name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Ui.locale()), Household.COLORS[p.color], 110, () -> pick(p.id));
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 84 * k);
            b.setContentDescription(name + (p.kids ? ", " + Ui.tr("Kids mode") : "") + (p.id == h.now().id ? ", " + Ui.tr("watching now") : ""));
            one.addView(b, new LinearLayout.LayoutParams(px(220), px(220)));
            TextView label = text(name, 30, WHITE);
            label.setPadding(0, px(22), 0, 0);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            one.addView(label);
            TextView sub = text(p.kids ? Ui.tr("Kids mode") : "", 23, DIM);
            sub.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            one.addView(sub);
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(px(290), LinearLayout.LayoutParams.WRAP_CONTENT);
            line.addView(one, at);
            if (p.id == h.now().id) now = b;
        }
        row(Ui.tr("Manage profiles"), "", this::openManage).setGravity(Gravity.CENTER);
        if (now != null) now.requestFocus();
    }

    private void pick(int id) {
        Household h = People.now(this);
        if (id == h.now().id) {
            finish();
            return;
        }
        prove(h.pinToLeave(), this::choose, () -> switchTo(id));
    }

    private void switchTo(int id) {
        switching = true;
        io.execute(() -> {
            try {
                People.switchTo(this, id);
            } catch (IOException | RuntimeException e) {
                AppLog.w("profiles: " + e);
                handler.post(() -> {
                    switching = false;
                    if (!isFinishing()) say(Ui.tr("The TV couldn't save that."));
                });
            }
        });
    }

    // MARK: - The profiles

    private void openManage() {
        prove(People.now(this).pinToLeave(), getIntent().getBooleanExtra(MANAGE, false) ? null : this::choose, () -> manage(-1));
    }

    private void manage(int focus) {
        Household h = People.now(this);
        start(Ui.tr("Profiles"), Ui.tr("Each has a watchlist, ratings, watched marks, tabs and accounts of its own. Apps, theme and the home's services are shared."),
                getIntent().getBooleanExtra(MANAGE, false) ? null : this::choose);
        Button at = null;
        for (Household.Person p : h.people) {
            Button b = row(People.name(p), (p.kids ? Ui.tr("Kids mode") : "") + (p.kids && p.id == h.now().id ? ", " : "") + (p.id == h.now().id ? Ui.tr("watching now") : ""),
                    () -> prove(People.now(this).pinToChange(p.id), () -> manage(p.id), () -> edit(p.id, 0)));
            if (at == null || p.id == focus) at = b;
        }
        if (h.people.size() < Household.MAX) row(Ui.tr("Add a profile"), "", this::add);
        if (h.people.size() > 1) {
            Button b = row(Ui.tr("Ask who's watching when the TV wakes"), h.ask ? Ui.tr("On") : Ui.tr("Off"), () -> save(x -> x.ask = !x.ask, () -> {
                io.execute(() -> People.asked(getApplicationContext()));   // from the next time on
                manage(0);
            }));
            if (focus == 0) at = b;
        }
        if (h.people.size() > 1) row(Ui.tr("Switch profile"), "", this::choose);
        if (at != null) at.requestFocus();
    }

    private void add() {
        start(Ui.tr("Add a profile"), Ui.tr("What is it called?"), () -> manage(-1));
        for (String name : new String[] {Ui.tr("Mum"), Ui.tr("Dad"), Ui.tr("Kids"), Ui.tr("Guest")}) row(name, "", () -> create(name));
        row(Ui.tr("Type a name…"), "", () -> askName("", this::create));
        page.getChildAt(2).requestFocus();
    }

    private void create(String name) {
        int[] id = {0};
        save(h -> {
            Household.Person p = h.add(name);
            if (p != null) id[0] = p.id;
        }, () -> { if (id[0] != 0) edit(id[0], 0); else manage(-1); });
    }

    private void askName(String was, Consumer<String> then) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setText(was);
        field.setSelection(was.length());
        field.setHint(Ui.tr("Name"));
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(Household.NAME_MAX)});
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        Consumer<String> take = s -> { if (!Household.name(s).isEmpty()) then.accept(Household.name(s)); };
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Ui.tr("Name")).setView(field)
                .setPositiveButton(Ui.tr("Save"), (d, w) -> take.accept(field.getText().toString()))
                .setNegativeButton(Ui.tr("Cancel"), null).create();
        field.setOnEditorActionListener((v, action, event) -> {
            dialog.dismiss();
            take.accept(field.getText().toString());
            return true;
        });
        dialog.show();
    }

    /** `focus`: the row the focus is on (0 the first). */
    private void edit(int id, int focus) {
        Household h = People.now(this);
        Household.Person p = h.get(id);
        if (p == null) {
            manage(-1);
            return;
        }
        boolean here = id == h.now().id;
        start(People.name(p), id == Household.FIRST ? Ui.tr("The first profile: what was on the TV before there were others. It can't be deleted.")
                : here ? "" : Ui.tr("Its accounts, tabs and languages are set in Free My TV's settings while it is the one watching."), () -> manage(id));
        List<Button> rows = new ArrayList<>();
        rows.add(row(Ui.tr("Name"), People.name(p), () -> askName(p.name, s -> save(x -> x.get(id).name = s, () -> edit(id, 0)))));
        Button color = row(Ui.tr("Color"), Ui.trf("{i} of {n}", "i", p.color + 1, "n", Household.COLORS.length),
                () -> save(x -> x.get(id).color = (p.color + 1) % Household.COLORS.length, () -> edit(id, 1)));
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Household.COLORS[p.color]);
        dot.setBounds(0, 0, px(34), px(34));
        color.setCompoundDrawables(null, null, dot, null);
        rows.add(color);
        if (h.mayBeKids(id)) {
            int kids = rows.size();
            rows.add(row(Ui.tr("Kids mode"), p.kids ? Ui.tr("On") : Ui.tr("Off"), () -> {
                Runnable turn = () -> save(x -> x.get(id).kids = !p.kids, () -> edit(id, kids));
                if (!p.kids && !h.pin.set()) newPin(() -> edit(id, kids), turn);
                else prove(p.kids && h.pin.set(), () -> edit(id, kids), turn);   // turned on a moment ago: nobody gave the PIN yet
            }));
            if (p.kids) {
                rows.add(row(Ui.tr("Titles rated up to"), Ui.trf("{n} years", "n", p.age), () -> {
                    int next = Ages.CHOICES[0];
                    for (int a : Ages.CHOICES) if (a > p.age) { next = a; break; }
                    final int age = next;
                    prove(People.now(this).pinToChange(id), () -> edit(id, kids + 1), () -> save(x -> x.get(id).age = age, () -> edit(id, kids + 1)));
                }));
                rows.add(row(Ui.tr("Allowed apps"), String.valueOf(p.apps.size()), () -> prove(People.now(this).pinToChange(id), () -> edit(id, kids + 2), () -> apps(id))));
                rows.add(row(Ui.tr("Change the PIN"), "", () -> prove(People.now(this).pin.set(), () -> edit(id, kids + 3),
                        () -> newPin(() -> edit(id, kids + 3), () -> edit(id, kids + 3)))));
            }
        }
        if (here && p.kids && !People.stale(this)) {
            rows.add(row(Ui.tr("Settings of this profile"), "", () -> {
                People.unlocked = true;
                startActivity(new Intent(this, SettingsActivity.class));
            }));
        }
        if (h.mayDelete(id)) rows.add(row(Ui.tr("Delete this profile"), "", () -> prove(People.now(this).pinToChange(id), () -> edit(id, 0), () -> {
            edit(id, 0);
            askDelete(id);
        })));
        if (p.kids) {
            note(Ui.tr("Only titles with a known age rating show; one without a rating is hidden. No downloads and no settings; leaving takes the PIN."));
            note(Ui.tr("This filters the home screen. It is not a lock on the TV: an app opened from here shows all it has, unless it has a kids' profile of its own, and Android's settings may be reached in other ways."));
        }
        rows.get(Math.min(focus, rows.size() - 1)).requestFocus();
    }

    private void askDelete(int id) {
        String name = People.name(People.now(this).get(id));
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Ui.trf("Delete {name}?", "name", name))
                .setMessage(Ui.tr("Its watched marks, what waits to be sent, Continue Watching and settings are deleted from the TV, and Simkl is signed out. What is on TMDB and Simkl stays there. This can't be undone."))
                .setPositiveButton(Ui.tr("Delete"), (d, w) -> {
                    busy = true;
                    io.execute(() -> {
                        boolean gone = false;
                        try {
                            gone = People.delete(getApplicationContext(), id);
                        } catch (IOException | RuntimeException e) {
                            AppLog.w("profiles: " + e);
                        }
                        final boolean all = gone;
                        handler.post(() -> {
                            busy = false;
                            manage(-1);
                            if (!all) say(Ui.tr("Not everything of it could be deleted."));
                        });
                    });
                })
                .setNegativeButton(Ui.tr("Cancel"), null).show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();   // one stray OK keeps it
    }

    // MARK: - A kids' profile's apps

    private void apps(int id) {
        start(Ui.tr("Allowed apps"), Ui.tr("The home screen, All Apps and the remote's app buttons open only these. Inside an app, its own rules apply."), () -> edit(id, 4));
        LinearLayout on = page;
        io.execute(() -> {   // a package query for each
            List<String[]> all = HomeApps.launchable(getApplicationContext());
            all.removeIf(a -> a[0].equals(getPackageName()));
            Collections.sort(all, (a, b) -> a[1].toLowerCase(Locale.ROOT).compareTo(b[1].toLowerCase(Locale.ROOT)));
            handler.post(() -> {
                if (page != on) return;
                List<String> chosen = new ArrayList<>(People.now(this).get(id).apps);
                for (String[] app : all) {
                    Button[] b = {null};
                    b[0] = row(app[1], chosen.contains(app[0]) ? Ui.tr("Allowed") : "", () -> {
                        if (!chosen.remove(app[0])) chosen.add(app[0]);
                        List<String> now = new ArrayList<>(chosen);
                        save(x -> {
                            x.get(id).apps.clear();
                            x.get(id).apps.addAll(now);
                        }, () -> {
                            boolean yes = now.contains(app[0]);
                            b[0].setText(yes ? app[1] + "  ·  " + Ui.tr("Allowed") : app[1]);
                            b[0].announceForAccessibility(yes ? Ui.tr("Allowed") : Ui.tr("Not allowed"));
                        });
                    });
                }
                if (page.getChildCount() > 2) page.getChildAt(2).requestFocus();
            });
        });
    }

    // MARK: - The PIN

    /** `then` once the PIN was given (at once when it isn't needed, or was given since this screen opened). */
    private void prove(boolean needed, Runnable backTo, Runnable then) {
        if (!needed || proved) {
            then.run();
            return;
        }
        askPin(Ui.tr("PIN"), Ui.tr("Forgotten? The README says how to remove it from a computer."), backTo, (digits, said) -> {
            io.execute(() -> {
                boolean[] right = {false};
                boolean failed = false;
                long now = System.currentTimeMillis();
                try {
                    if (People.now(getApplicationContext()).pin.waitLeft(now) == 0) {
                        People.edit(getApplicationContext(), false, h -> h.pin.tried(now));   // counted before it is known
                        People.edit(getApplicationContext(), false, h -> right[0] = h.pin.check(digits));
                    }
                } catch (IOException | RuntimeException e) {
                    AppLog.w("profiles: " + e.getClass().getSimpleName());
                    failed = true;
                }
                final boolean ok = right[0] && !failed;
                handler.post(() -> {
                    busy = false;
                    if (ok) {
                        proved = true;
                        then.run();
                    } else {
                        said.accept(Ui.tr("Wrong PIN"));
                    }
                });
            });
        });
    }

    /** Asked twice, then saved. */
    private void newPin(Runnable backTo, Runnable then) {
        askPin(Ui.tr("New PIN"), Ui.tr("Four digits, asked for when someone leaves a kids' profile or changes it."), backTo, (first, said) -> {
            busy = false;
            askPin(Ui.tr("New PIN"), Ui.tr("The same four digits again."), backTo, (second, saidAgain) -> {
                busy = false;
                if (!first.equals(second)) {
                    newPin(backTo, then);
                    page.announceForAccessibility(Ui.tr("They weren't the same."));
                    ((TextView) page.getChildAt(1)).setText(Ui.tr("They weren't the same."));
                    return;
                }
                save(h -> h.pin.choose(first), () -> {
                    proved = true;
                    then.run();
                });
            });
        });
    }

    private interface Entered { void pin(String digits, Consumer<String> say); }

    private void askPin(String title, String help, Runnable backTo, Entered done) {
        start(title, help, backTo);
        TextView dots = text("", 60, WHITE), message = text("", 26, 0xFFFFC266);
        page.addView(dots);
        page.addView(message);
        StringBuilder typed = new StringBuilder();
        Runnable show = () -> {
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < Pin.DIGITS; i++) s.append(i < typed.length() ? "● " : "○ ");
            dots.setText(s.toString().trim());
            dots.setContentDescription(Ui.trf("{i} of {n}", "i", typed.length(), "n", Pin.DIGITS));
        };
        show.run();
        boolean asking = done != null && People.now(this).pin.set() && !proved;
        Runnable[] tick = {null};
        tick[0] = () -> {   // too many wrong ones: the wait counts down
            long left = asking ? People.now(this).pin.waitLeft(System.currentTimeMillis()) : 0;
            if (left > 0) {
                long s = (left + 999) / 1000;
                message.setText(Ui.trf("Too many wrong tries. Again in {time}.", "time", String.format(Ui.locale(), "%d:%02d", s / 60, s % 60)));
                handler.postDelayed(tick[0], 1000);
            } else if (message.getTag() != null) {
                message.setTag(null);
                message.setText("");
            }
        };
        Consumer<String> say = s -> {
            typed.setLength(0);
            show.run();
            message.setText(s);
            long left = People.now(this).pin.waitLeft(System.currentTimeMillis());
            if (asking && left > 0) {
                message.setTag("wait");
                tick[0].run();
            }
            message.announceForAccessibility(message.getText());
        };
        digit = c -> {
            if (busy || (asking && People.now(this).pin.waitLeft(System.currentTimeMillis()) > 0)) return;
            if (typed.length() >= Pin.DIGITS) return;
            typed.append(c);
            if (message.getTag() == null) message.setText("");
            show.run();
            dots.announceForAccessibility(dots.getContentDescription());
            if (typed.length() == Pin.DIGITS) {
                busy = true;
                done.pin(typed.toString(), say);
            }
        };
        Consumer<Character> type = digit;
        GridLayout keys = new GridLayout(this);
        keys.setColumnCount(3);
        Button five = null;
        for (String key : new String[] {"1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "⌫"}) {
            View v;
            if (key.isEmpty()) {
                v = new View(this);
            } else if (key.equals("⌫")) {
                v = button(key, 0x1FFFFFFF, 18, () -> {
                    if (typed.length() > 0) typed.setLength(typed.length() - 1);
                    show.run();
                });
                v.setContentDescription(Ui.tr("Delete the last digit"));
            } else {
                Button b = button(key, 0x1FFFFFFF, 18, () -> type.accept(key.charAt(0)));
                if (key.equals("5")) five = b;
                v = b;
            }
            GridLayout.LayoutParams at = new GridLayout.LayoutParams();
            at.width = px(130);
            at.height = px(96);
            at.setMargins(px(8), px(8), px(8), px(8));
            keys.addView(v, at);
        }
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        at.gravity = Gravity.CENTER_HORIZONTAL;
        page.addView(keys, at);
        if (five != null) five.requestFocus();
        message.setTag("wait");
        tick[0].run();
    }
}
