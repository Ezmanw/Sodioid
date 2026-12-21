package dev.sodioid;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

/** Saves any Java crash so the next launch can show exactly what went wrong. */
final class CrashLog {
    private CrashLog() { }

    private static File file(Context c) { return new File(c.getFilesDir(), "last-crash.txt"); }

    static void install(Context ctx) {
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try (FileOutputStream o = new FileOutputStream(file(app))) {
                String s = "Sodioid " + BuildInfo.VERSION + " on " + Build.MODEL + ", Android "
                        + Build.VERSION.RELEASE + "\nthread " + t.getName() + "\n" + Log.getStackTraceString(e);
                o.write(s.getBytes());
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    static String peekLast(Context c) {
        try {
            File f = file(c);
            return f.exists() ? new String(Files.readAllBytes(f.toPath())) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static String takeLast(Context c) {
        String s = peekLast(c);
        if (s != null) file(c).delete();
        return s;
    }
}
