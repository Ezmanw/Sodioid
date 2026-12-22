package dev.sodioid;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;

/** Do Not Disturb on the phone while the VM is in front. The phone's own DND exceptions still apply. */
final class QuietMode {
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("sodioid", Context.MODE_PRIVATE); }

    static boolean enabled(Context c) { return prefs(c).getBoolean("quiet", false); }
    static void setEnabled(Context c, boolean on) { prefs(c).edit().putBoolean("quiet", on).apply(); }
    static boolean allowed(Context c) { return c.getSystemService(NotificationManager.class).isNotificationPolicyAccessGranted(); }

    static void enter(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!enabled(c) || !allowed(c) || prefs(c).getBoolean("quiet_on", false)) return;
        // Leave a DND the user turned on themselves alone
        if (nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL) return;
        prefs(c).edit().putBoolean("quiet_on", true).commit();
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
    }

    /** Also undoes what a crashed run left on. */
    static void leave(Context c) {
        if (!prefs(c).getBoolean("quiet_on", false)) return;
        if (allowed(c)) c.getSystemService(NotificationManager.class)
                .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
        prefs(c).edit().putBoolean("quiet_on", false).commit();
    }
}
