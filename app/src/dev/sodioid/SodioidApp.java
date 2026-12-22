package dev.sodioid;

import android.app.Application;

public class SodioidApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
        try { QuietMode.leave(this); } catch (RuntimeException ignored) { }
    }
}
