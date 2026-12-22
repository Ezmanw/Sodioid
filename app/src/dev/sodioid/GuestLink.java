package dev.sodioid;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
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
        try { ctx.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network); }
        catch (IllegalArgumentException ignored) { }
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
        Intent now = ctx.registerReceiver(battery, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (now != null) sendBattery(now);
        watchNetwork();
        // The phone decides when the screen sleeps
        run("screen always on", "settings put system screen_off_timeout 2147483647; settings put global stay_on_while_plugged_in 15");
        // Blurring the whole screen behind the shade every frame is the most expensive thing the guest draws. Once:
        // it can be switched back on in the guest's developer options
        android.content.SharedPreferences p = ctx.getSharedPreferences("sodioid", Context.MODE_PRIVATE);
        if (!p.getBoolean("guest_blur_off", false) && run("blur off", "settings put global disable_window_blurs 1") != null)
            p.edit().putBoolean("guest_blur_off", true).apply();
        sendEdges();
        later(() -> run("screen layers", "dumpsys SurfaceFlinger | grep -iE 'ScreenDecor|NavigationBar|StatusBar|cached set|layer caching|blur' | sort | uniq -c | sort -rn | cut -c1-170 | head -24 | tr '\\n' '|'"), 60000);
        run("crashes while starting", "logcat -b crash -d | grep -E 'FATAL|Caused by|Abort message' | cut -c1-400 | head -20 | tr '\\n' '|'");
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
        // Android puts the boot line's shape in force itself. Asking for the same shape again only has it
        // checked, and on a busy guest a failed check takes it away.
        if (edgesSent == null && edgesTries == 0) {
            String boot = run("screen shape at boot", "getprop sys.kernarium.edges.boot");
            if (boot != null && boot.startsWith("applied")) { edgesSent = e; return; }
            // It skips that after a crash while starting: ask later, when the guest has calmed down
            edgesTries = 1;
            later(this::sendEdges, 45000);
            return;
        }
        String prefix = "v=1 n=" + id + " g=" + edgesGeneration++ + " ";
        // A shape that failed its check is refused from then on; a corner one pixel rounder is another shape
        String body = edgesTries < 2 ? e : e.replaceAll("rt=(\\d+)", "rt=" + (rounded(e) + edgesTries - 1));
        run("screen shape " + body, "settings put global kernarium_display_edges '" + prefix + "m=a " + body + "'");
        later(() -> {
            String r = run("screen shape answer", "getprop sys.kernarium.edges.state");
            if (r != null && r.startsWith(prefix) && r.contains("s=applied")) { edgesTries = 1; edgesSent = e; }
            else if (edgesTries++ < 4) later(this::sendEdges, 30000);
        }, 20000);
    }

    private static int rounded(String e) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("rt=(\\d+)").matcher(e);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** Nothing waits on the worker: the battery and network go first whatever the guest is doing. */
    private void later(Runnable r, long ms) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try { work.execute(r); } catch (java.util.concurrent.RejectedExecutionException stop) { }
        }, ms);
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

    /** The guest's Wi-Fi is the phone's connection: off when the phone is offline, metered when it is. */
    private String networkSent;
    private volatile String networkNow;
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
            networkIs(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ? "free" : "metered");
        }
        @Override public void onLost(Network n) { networkIs("offline"); }
    };

    private void watchNetwork() {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        if (cm.getActiveNetwork() == null) networkIs("offline");
        cm.registerDefaultNetworkCallback(network);
    }

    private void networkIs(String now) {
        if (now.equals(networkNow) || stopped) return;
        networkNow = now;
        try { work.execute(this::sendNetwork); } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private void sendNetwork() {
        String now = networkNow;
        if (now.equals(networkSent)) return;
        // Moving between Wi-Fi and mobile data goes through a moment of "offline"
        if (now.equals("offline")) { sleep(4000); if (!now.equals(networkNow)) return; }
        android.content.SharedPreferences p = ctx.getSharedPreferences("sodioid", Context.MODE_PRIVATE);
        String c;
        if (now.equals("offline")) {
            c = "if [ \"$(settings get global wifi_on)\" != 0 ]; then cmd wifi set-wifi-enabled disabled; echo turned off; fi";
        } else {
            // Only turn back on what this turned off, not what was switched off inside the guest. True to begin
            // with: before there was a network card, Android gave up on Wi-Fi and stored it as off
            c = (p.getBoolean("guest_wifi_off", true) ? "cmd wifi set-wifi-enabled enabled; " : "")
                    + "cmd netpolicy set metered-network VirtWifi " + (now.equals("metered") ? "true" : "false");
        }
        String r = run("network " + now, c);
        if (r == null) return;
        if (!now.equals("offline")) p.edit().putBoolean("guest_wifi_off", false).apply();
        else if (r.contains("turned off")) p.edit().putBoolean("guest_wifi_off", true).apply();
        networkSent = now;
        later(() -> run("Wi-Fi in the VM", "cmd wifi status | grep -E '^Wifi|Supplicant|connected' | cut -c1-160 | head -4 | tr '\\n' '|'"), 25000);
    }

    /** Closing the flip locks the guest; opening it wakes it. */
    void folded(boolean closed) {
        if (!booted || stopped) return;
        work.execute(() -> run(closed ? "phone closed" : "phone opened",
                closed ? "input keyevent SLEEP" : "input keyevent WAKEUP; wm dismiss-keyguard"));
    }
}
