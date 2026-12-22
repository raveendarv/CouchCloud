package io.freemytv;

import android.app.Application;

/** Gives Prefs a context in every process. */
public class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        People.init(this);   // whose settings and files this process reads
        Prefs.init(this);
    }
}
