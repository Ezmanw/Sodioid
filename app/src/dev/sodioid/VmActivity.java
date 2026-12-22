package dev.sodioid;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.DisplayCutout;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The screen you land on when tapping the icon: fullscreen, drawn into the
 * camera cutout. For now it shows the guest's console; later the Android
 * guest's display replaces it.
 */
public class VmActivity extends Activity implements Engine.Listener {
    private TextView console;
    private TextView status;
    private ScrollView scroll;
    private TextView splash, logs;
    private boolean logsOpen;
    private Engine engine;
    private boolean crashScreen;
    private android.widget.LinearLayout setup;
    private TextView setupText;
    private android.widget.Button setupButton;
    private volatile boolean installing;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        // If the app crashed last time, show only the error on a screen that
        // uses nothing that could have caused it. Next launch boots normally.
        String crash = CrashLog.takeLast(this);
        if (crash != null) {
            crashScreen = true;
            showCrash(crash);
            return;
        }

        sensors = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        hinge = sensors.getDefaultSensor(android.hardware.Sensor.TYPE_HINGE_ANGLE);

        engine = Engine.get(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // The guest's display, fullscreen (including the camera cutout area).
        android.view.SurfaceView screen = new android.view.SurfaceView(this);
        screen.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
            @Override public void surfaceCreated(android.view.SurfaceHolder h) { Gpu.nativeSetSurface(h.getSurface()); }
            @Override public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int hh) { Gpu.nativeSetSurface(h.getSurface()); }
            @Override public void surfaceDestroyed(android.view.SurfaceHolder h) { Gpu.nativeSetSurface(null); }
        });
        screen.setOnTouchListener((v, e) -> { sendTouch(v, e); return true; });
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1, android.view.Gravity.CENTER));
        // Another shape of screen (the flip's cover) shows the guest whole, not stretched
        root.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
            android.graphics.Point g = engine.guestSize();
            int w = r - l, h = bt - t;
            if (g == null || w <= 0 || h <= 0) return;
            float scale = Math.min(w / (float) g.x, h / (float) g.y);
            int sw = Math.round(g.x * scale), sh = Math.round(g.y * scale);
            if (w - sw < w / 50) sw = w;
            if (h - sh < h / 50) sh = h;
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) screen.getLayoutParams();
            int nw = sw == w ? -1 : sw, nh = sh == h ? -1 : sh;
            if (p.width != nw || p.height != nh) {
                p.width = nw;
                p.height = nh;
                v.post(() -> screen.setLayoutParams(p));
            }
        });

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.argb(0xb0, 0, 0, 0));
        console = new TextView(this);
        console.setTypeface(Typeface.MONOSPACE);
        console.setTextSize(10);
        console.setTextColor(Color.rgb(0xd8, 0xe8, 0xd0));
        console.setTextIsSelectable(true);
        scroll.addView(console);
        root.addView(scroll);

        status = new TextView(this);
        status.setTextColor(Color.rgb(0xf6, 0xb0, 0x7a));
        status.setBackgroundColor(Color.argb(0xcc, 0x1e, 0x17, 0x12));
        status.setTextSize(13);
        status.setPadding(24, 16, 24, 16);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM);
        root.addView(status, sp);
        // A bare "starting" line until Android draws; then nothing but the guest.
        splash = new TextView(this);
        splash.setTextColor(Color.rgb(0x9a, 0x94, 0x8c));
        splash.setTextSize(15);
        splash.setGravity(android.view.Gravity.CENTER);
        splash.setBackgroundColor(Color.BLACK);
        splash.setText("Starting LineageOS…");
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        // While Android starts, its log is one tap away; once it is up there is nothing but the guest.
        logs = new TextView(this);
        logs.setText("Logs");
        logs.setTextSize(13);
        logs.setTextColor(Color.rgb(0x9a, 0x94, 0x8c));
        logs.setPadding(48, 28, 48, 28);
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setCornerRadius(80);
        pill.setColor(Color.argb(0xc0, 0x22, 0x1e, 0x1a));
        logs.setBackground(pill);
        logs.setOnClickListener(v -> { logsOpen = !logsOpen; showGuest(); scrollToEnd(); });
        logs.setVisibility(android.view.View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = 120;
        root.addView(logs, lp);
        // First run: set up the LineageOS image (Wi-Fi download) or run the self-test.
        setup = new android.widget.LinearLayout(this);
        setup.setOrientation(android.widget.LinearLayout.VERTICAL);
        setup.setBackgroundColor(Color.rgb(0x1e, 0x17, 0x12));
        setup.setPadding(56, 260, 56, 56);
        TextView title = new TextView(this);
        title.setText("Sodioid");
        title.setTextSize(30);
        title.setTextColor(Color.rgb(0xf6, 0xb0, 0x7a));
        setup.addView(title);
        setupText = new TextView(this);
        setupText.setTextColor(Color.rgb(0xee, 0xe4, 0xd8));
        setupText.setTextSize(15);
        setupText.setPadding(0, 24, 0, 40);
        setupText.setText("LineageOS 24 (Android 17) isn't installed yet.\n\n"
                + "It downloads once, about 660 MB, from Kernarium's Andarium release on GitHub, "
                + "and only over Wi-Fi unless you allow mobile data in the Sodioid menu "
                + "(long-press the app icon).\n\nIt then needs about 4 GB of storage.");
        setup.addView(setupText);
        setupButton = new android.widget.Button(this);
        setupButton.setText("Download LineageOS 24");
        setupButton.setAllCaps(false);
        setupButton.setOnClickListener(v -> install());
        setup.addView(setupButton);
        android.widget.Button selfTest = new android.widget.Button(this);
        selfTest.setText("Run the engine self-test instead");
        selfTest.setAllCaps(false);
        selfTest.setOnClickListener(v -> { setup.setVisibility(android.view.View.GONE); engine.start(false); showGuest(); });
        setup.addView(selfTest);
        setup.setVisibility(android.view.View.GONE);
        root.addView(setup, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        UiUtil.goFullscreen(this);

        // Keep text out from under the camera cutout; the window itself
        // still covers it (the guest display will use the full area).
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            DisplayCutout dc = insets.getDisplayCutout();
            int top = dc != null ? dc.getSafeInsetTop() : 0;
            scroll.setPadding(12, top + 8, 12, 160);
            return insets;
        });

        engine = Engine.get(this);
    }

    private void showCrash(String crash) {
        android.widget.LinearLayout l = new android.widget.LinearLayout(this);
        l.setOrientation(android.widget.LinearLayout.VERTICAL);
        l.setPadding(32, 160, 32, 32);
        android.widget.Button copy = new android.widget.Button(this);
        copy.setText("Copy crash report");
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Sodioid crash", crash));
            android.widget.Toast.makeText(this, "Copied. Open Sodioid again to retry.",
                    android.widget.Toast.LENGTH_LONG).show();
        });
        l.addView(copy);
        TextView t = new TextView(this);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(10);
        t.setTextIsSelectable(true);
        t.setText("Sodioid crashed last time. Send this to get it fixed:\n\n" + crash);
        ScrollView s = new ScrollView(this);
        s.addView(t);
        l.addView(s);
        setContentView(l);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (crashScreen) return;
        UiUtil.goFullscreen(this);
        QuietMode.enter(this);
        engine.setEdges(UiUtil.edges(this));
        if (hinge != null) sensors.registerListener(onHinge, hinge, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        if (closed) { closed = false; engine.folded(false); }
        engine.addListener(this);
        console.setText(tail(engine.logText()));
        if (!engine.isRunning() && engine.exitCode() == null) {
            if (new ImageStore(this).installed()) {
                engine.start(true);
                showGuest();
            } else if (!installing) {
                setup.setVisibility(android.view.View.VISIBLE);
            }
        } else if (engine.isRunning()) {
            showGuest();
        } else {
            showExit(engine.exitCode());
        }
        scrollToEnd();
    }

    private static String tail(String s) { return s.length() > 20000 ? s.substring(s.length() - 20000) : s; }

    @Override
    protected void onPause() {
        if (engine != null) engine.removeListener(this);
        if (!crashScreen) QuietMode.leave(this);
        super.onPause();
    }

    /** Folding the phone shut stops the activity: lock the guest too, and wake it when opened. */
    private android.hardware.SensorManager sensors;
    private android.hardware.Sensor hinge;
    private float angle = 180;
    private boolean closed;
    private final android.hardware.SensorEventListener onHinge = new android.hardware.SensorEventListener() {
        @Override public void onSensorChanged(android.hardware.SensorEvent e) {
            angle = e.values[0];
            if (stopped) foldCheck();
        }
        @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) { }
    };
    private boolean stopped;

    private void foldCheck() {
        if (!closed && angle < 20) { closed = true; engine.folded(true); }
    }

    @Override
    protected void onStart() {
        super.onStart();
        stopped = false;
    }

    @Override
    protected void onStop() {
        stopped = true;
        if (hinge != null) foldCheck();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (sensors != null) sensors.unregisterListener(onHinge);
        super.onDestroy();
    }

    @Override
    public void onLine(String line) {
        runOnUiThread(() -> {
            console.append(line + "\n");
            // keep the on-screen console small: a huge TextView stalls and kills the app
            CharSequence t = console.getText();
            if (t.length() > 40000) console.setText(t.subSequence(t.length() - 20000, t.length()));
            if (line.startsWith("[guest]")) status.setText(line);
            if (splash.getVisibility() == android.view.View.VISIBLE && engine.guestDrawing()
                    || logs.getVisibility() == android.view.View.VISIBLE && engine.guestBooted()) showGuest();
            scrollToEnd();
        });
    }

    @Override
    public void onExit(int code, String diagnosis) {
        runOnUiThread(() -> showExit(code));
    }

    /** The guest fills the screen; the console is only for the self-test and for failures. */
    private void showGuest() {
        boolean guest = engine.isAndroid();
        boolean drawing = engine.guestDrawing();
        boolean starting = guest && !engine.guestBooted();
        if (!starting) logsOpen = false;
        logs.setVisibility(starting ? android.view.View.VISIBLE : android.view.View.GONE);
        logs.setText(logsOpen ? "Hide logs" : "Logs");
        scroll.bringToFront();
        logs.bringToFront();
        scroll.setVisibility(guest && !logsOpen ? android.view.View.GONE : android.view.View.VISIBLE);
        status.setVisibility(guest ? android.view.View.GONE : android.view.View.VISIBLE);
        splash.setVisibility(guest && !drawing ? android.view.View.VISIBLE : android.view.View.GONE);
        // The guest is meant to stay on for as long as it is in front.
        if (guest) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private static void sendTouch(android.view.View v, android.view.MotionEvent e) {
        int action = e.getActionMasked(), index = e.getActionIndex();
        for (int i = 0; i < e.getPointerCount(); i++) {
            int what;
            if (action == android.view.MotionEvent.ACTION_CANCEL) what = Gpu.CANCEL;
            else if (action == android.view.MotionEvent.ACTION_MOVE) what = Gpu.MOVE;
            else if (i != index) continue;
            else if (action == android.view.MotionEvent.ACTION_DOWN
                    || action == android.view.MotionEvent.ACTION_POINTER_DOWN) what = Gpu.DOWN;
            else if (action == android.view.MotionEvent.ACTION_UP
                    || action == android.view.MotionEvent.ACTION_POINTER_UP)
                what = (e.getFlags() & android.view.MotionEvent.FLAG_CANCELED) != 0 ? Gpu.CANCEL : Gpu.UP;
            else continue;
            Gpu.nativeTouch(e.getPointerId(i), Math.round(e.getX(i) * 32767f / Math.max(1, v.getWidth() - 1)),
                    Math.round(e.getY(i) * 32767f / Math.max(1, v.getHeight() - 1)), what);
        }
    }

    /** Back belongs to the guest while it is on screen. */
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (crashScreen || engine == null || !engine.isRunning() || !engine.isAndroid()) {
            super.onBackPressed();
            return;
        }
        Gpu.nativeKey(Gpu.KEY_BACK, true);
        Gpu.nativeKey(Gpu.KEY_BACK, false);
    }

    /** So do the volume keys once Android is on screen. */
    private static int volumeKey(int code) {
        return code == android.view.KeyEvent.KEYCODE_VOLUME_UP ? Gpu.KEY_VOLUMEUP
                : code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN ? Gpu.KEY_VOLUMEDOWN : 0;
    }

    private boolean guestInFront() {
        return !crashScreen && engine != null && engine.isRunning() && engine.isAndroid() && engine.guestDrawing();
    }

    @Override
    public boolean onKeyDown(int code, android.view.KeyEvent e) {
        int k = volumeKey(code);
        if (k == 0 || !guestInFront()) return super.onKeyDown(code, e);
        if (e.getRepeatCount() == 0) Gpu.nativeKey(k, true);    // the guest repeats held keys itself
        return true;
    }

    @Override
    public boolean onKeyUp(int code, android.view.KeyEvent e) {
        int k = volumeKey(code);
        if (k == 0 || !guestInFront()) return super.onKeyUp(code, e);
        Gpu.nativeKey(k, false);
        return true;
    }

    private void showExit(Integer code) {
        logs.setVisibility(android.view.View.GONE);
        splash.setVisibility(android.view.View.GONE);
        status.setVisibility(android.view.View.VISIBLE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean ok = engine.logText().contains("[guest] RESULT: ALL PASS");
        status.setText(ok ? "Guest self-test passed. Long-press the icon → Sodioid menu to copy the log."
                : "Stopped (code " + code + "). See diagnosis above. Long-press the icon → Sodioid menu.");
        scroll.setVisibility(android.view.View.VISIBLE);
        console.setText(tail(engine.logText()));
        scrollToEnd();
    }

    private void install() {
        if (installing) return;
        installing = true;
        setupButton.setEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ImageStore store = new ImageStore(this);
        new Thread(() -> {
            StringBuilder log = new StringBuilder();
            try {
                store.install(new ImageStore.Progress() {
                    @Override public void onProgress(String what, long done, long total) {
                        String pct = total > 0 ? String.format(" %d%% (%d / %d MB)", done * 100 / total, done >> 20, total >> 20) : "";
                        runOnUiThread(() -> setupText.setText(what + pct + "\n\n" + log));
                    }
                    @Override public void onLog(String line) {
                        log.append(line).append('\n');
                        android.util.Log.i("Sodioid", line);
                        runOnUiThread(() -> setupText.setText(log.toString()));
                    }
                });
                runOnUiThread(() -> {
                    setup.setVisibility(android.view.View.GONE);
                    engine.start(true);
                    showGuest();
                });
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.toString();
                runOnUiThread(() -> {
                    setupText.setText("Setup stopped: " + msg + "\n\nTap Download to try again "
                            + "(a download resumes where it stopped).\n\n" + log);
                    setupButton.setEnabled(true);
                });
            } finally {
                installing = false;
                runOnUiThread(() -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            }
        }, "sodioid-install").start();
    }

    private void scrollToEnd() { scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN)); }
}
