package dev.sodioid;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Makes the guest feel like the phone: vibration, screen shape, battery, always-on screen, folding. */
final class GuestLink {
    interface Log { void line(String s); }

    private final Context ctx;
    private final Log log;
    private final ExecutorService work = Executors.newSingleThreadExecutor(r -> new Thread(r, "guest-link"));
    private volatile boolean stopped, booted;
    private volatile String edges;      // what the screen looks like, for the guest's edges service
    private String edgesSent, batterySent;
    private int edgesGeneration = 1, edgesTries;
    private final String id = Long.toHexString(System.currentTimeMillis() & 0xffffffffL | 0x100000000L).substring(1);

    private final BroadcastReceiver battery = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { work.execute(() -> sendBattery(i)); }
    };

    GuestLink(Context c, Log l) { ctx = c; log = l; }

    void start() {
        Thread h = new Thread(() -> {
            Haptics haptics = new Haptics(ctx);
            while (!stopped) { haptics.serve(); sleep(3000); }
        }, "haptics");
        h.setDaemon(true);
        h.start();
        work.execute(this::waitForBoot);
    }

    void stop() {
        stopped = true;
        try { ctx.unregisterReceiver(battery); } catch (IllegalArgumentException ignored) { }
        work.shutdownNow();
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void waitForBoot() {
        String last = "";
        while (!stopped && !Thread.currentThread().isInterrupted()) {
            try {
                if (Adb.shell("getprop sys.boot_completed").equals("1")) break;
            } catch (IOException e) {
                if (!last.equals(e.getMessage())) log.line("link: " + (last = String.valueOf(e.getMessage())));
            }
            sleep(2000);
        }
        if (stopped) return;
        booted = true;
        log.line("link: connected to Android in the VM");
        // The phone decides when the screen sleeps
        run("screen always on", "settings put system screen_off_timeout 2147483647; settings put global stay_on_while_plugged_in 15");
        run("crashes while starting", "logcat -b crash -d | grep -E 'FATAL|Caused by|^.{0,60}: \\*\\*\\*' | cut -c1-400 | head -20");
        sendEdges();
        Intent now = ctx.registerReceiver(battery, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (now != null) sendBattery(now);
    }

    private String run(String what, String command) {
        try {
            String r = Adb.shell(command);
            if (!r.isEmpty()) log.line("link: " + what + ": " + r);
            return r;
        } catch (IOException e) {
            log.line("link: " + what + " failed: " + e.getMessage());
            return null;
        }
    }

    /**
     * The phone's camera cutout and corners, in guest pixels: "top=x,y,w,h bottom=- rt= rb= pad=".
     * The status bar keeps clear of them.
     */
    void setEdges(String body) {
        edges = body;
        if (booted && !stopped) work.execute(this::sendEdges);
    }

    private void sendEdges() {
        String e = edges;
        if (e == null || e.equals(edgesSent)) return;
        String prefix = "v=1 n=" + id + " g=" + edgesGeneration++ + " ";
        String r = run("screen shape " + e, "settings put global kernarium_display_edges '" + prefix + "m=a " + e + "'; "
                + "i=0; while [ $i -lt 100 ]; do s=$(getprop sys.kernarium.edges.state); case \"$s\" in *s=pending) ;; '"
                + prefix + "'*) echo \"$s\"; exit;; esac; i=$((i+1)); sleep 0.2; done; echo \"no answer: $s\"");
        if (r == null) return;
        if (r.contains("s=error") && edgesTries++ < 3) {    // the guest is still busy starting
            sleep(5000);
            if (!stopped) sendEdges();
            return;
        }
        edgesTries = 0;
        edgesSent = e;
    }

    private void sendBattery(Intent i) {
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int plug = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int state = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING);
        if (level < 0 || scale <= 0) return;
        // Each value counts the moment it is set, and a battery that is present, at 0 % and not
        // charging makes Android power off. So: the level first (never 0), "present" last.
        String s = "set level " + Math.max(1, level * 100 / scale) + ";set status " + state
                + ";set ac " + (plug == BatteryManager.BATTERY_PLUGGED_AC ? 1 : 0)
                + ";set usb " + (plug == BatteryManager.BATTERY_PLUGGED_USB ? 1 : 0)
                + ";set wireless " + (plug == BatteryManager.BATTERY_PLUGGED_WIRELESS ? 1 : 0)
                + ";set present 1";
        if (s.equals(batterySent)) return;
        if (run("battery", "dumpsys battery " + s.replace(";", "; dumpsys battery ")) != null) batterySent = s;
    }

    /** Closing the flip locks the guest; opening it wakes it. */
    void folded(boolean closed) {
        if (!booted || stopped) return;
        work.execute(() -> run(closed ? "phone closed" : "phone opened",
                closed ? "input keyevent SLEEP" : "input keyevent WAKEUP; wm dismiss-keyguard"));
    }
}
