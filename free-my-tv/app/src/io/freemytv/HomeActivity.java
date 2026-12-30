package io.freemytv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.TextView;

/**
 * The Free My TV home screen (Android's "Home" role in Free My TV mode). It runs in the :home process: if it crashes,
 * the safety net in the main process keeps working. On the 3rd crash within 5 min, the Watchdog gives the home screen
 * back to the TV's original one.
 */
public class HomeActivity extends Activity {
    private HomeView home;
    private static boolean setupShown;   // once per start: Home leaves it, and the app's icon goes on with it
    private int prefsVersion = Prefs.version;   // settings changed while we were away: start over

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Watchdog.install(this);
        if (Watchdog.crashedTooOften(this)) {
            // Don't try to draw again: only show a notice while the main process restores the original home screen.
            HomeMode.requestRevertHome(this);
            TextView t = new TextView(this);
            t.setText(Ui.tr("Free My TV's home screen ran into a problem.\nGoing back to the TV's original home screen…"));
            t.setTextColor(Color.WHITE);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            t.setGravity(Gravity.CENTER);
            t.setBackgroundColor(Color.rgb(7, 11, 30));
            setContentView(t);
            return;
        }
        long started = android.os.SystemClock.elapsedRealtime();
        if (Prefs.setupPending() && !setupShown) {   // before HomeView, which writes settings of its own
            setupShown = true;
            startActivity(new Intent(this, SettingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        People.listenForSleep(this);
        Ui.init(this);
        home = new HomeView(this);
        setContentView(home);
        AppLog.w("home created in " + (android.os.SystemClock.elapsedRealtime() - started) + " ms, " + started / 1000 + " s after power on");
        getWindow().setBackgroundDrawable(null);
    }

    @Override protected void onResume() {
        super.onResume();
        // TCL (Smart TV Pro, Android 11) marks the home activity translucent (occludesParent=false) though its theme is
        // opaque: the app just left stays visible under it, and when its layer waits on a frame it never draws, it
        // stays on screen over ours. Opaque again; setTranslucent is public from Android 11.
        if (RemoteKeys.TCL && Build.VERSION.SDK_INT >= 30) setTranslucent(false);
        if (prefsVersion != Prefs.version) {
            prefsVersion = Prefs.version;
            HomeData.get(this).settingsChanged();
            recreate();   // a new language or city: draw everything again
            return;
        }
        if (home != null) home.resume();
        if (home != null && People.shouldAsk(this)) startActivity(new Intent(this, ProfilesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Backup.soon(this);   // TCL's TV Manager can clear our data: keep a copy, or bring it back
    }

    @Override protected void onPause() {
        if (home != null) home.pause();
        super.onPause();
    }

    @Override protected void onStart() {
        super.onStart();
        if (home != null) home.inView(true);
    }

    @Override protected void onStop() {
        if (home != null) home.inView(false);
        super.onStop();
    }

    /**
     * Home button pressed: an open page (the Info page a title was played from, Search, All Apps) closes; the tab and
     * the focused card stay as they are. Back from an app, instead, returns to the page it was opened from.
     */
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // On the home screen itself: Android pauses it just before (running is already false), but the window keeps
        // the focus; coming from another app, it doesn't have it yet.
        if (home == null) return;
        if (RemoteKeys.VOICE.equals(intent.getAction())) home.voiceKey();   // the Assistant button on the Search page: not Home
        else home.reset(home.isRunning() || home.hasWindowFocus());
    }

    @Override protected void onDestroy() {
        if (home != null) home.destroy();
        super.onDestroy();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_COMPLETE) Recs.get(this).trim();
    }

    /** Google TV's voice input answered (the Search page's voice input through the remote's microphone). */
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (home != null) home.activityResult(requestCode, resultCode, data);
    }

    /** The microphone permission's answer (the Search page's voice input). */
    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (home != null) home.permissionResult(requestCode, results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (RemoteKeys.onKey(this, event)) return true;
        int code = event.getKeyCode();
        // Which code a remote's special button sends (the Assistant button, say) is only known from here.
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && !KeyEvent.isModifierKey(code)
                && code != KeyEvent.KEYCODE_BACK && (code < KeyEvent.KEYCODE_DPAD_UP || code > KeyEvent.KEYCODE_DPAD_CENTER)
                && code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            AppLog.w("key " + KeyEvent.keyCodeToString(code) + " scan " + event.getScanCode());
        }
        if (home != null && home.onKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

}
