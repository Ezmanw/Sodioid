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
    private Engine engine;
    private boolean crashScreen;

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

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // The guest's display, fullscreen (including the camera cutout area).
        android.view.SurfaceView screen = new android.view.SurfaceView(this);
        screen.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
            @Override public void surfaceCreated(android.view.SurfaceHolder h) { Gpu.nativeSetSurface(h.getSurface()); }
            @Override public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int hh) { Gpu.nativeSetSurface(h.getSurface()); }
            @Override public void surfaceDestroyed(android.view.SurfaceHolder h) { Gpu.nativeSetSurface(null); }
        });
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));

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
        // Tap the status line to show/hide the console over the guest screen.
        status.setOnClickListener(v -> scroll.setVisibility(
                scroll.getVisibility() == android.view.View.VISIBLE ? android.view.View.GONE : android.view.View.VISIBLE));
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
        engine.addListener(this);
        console.setText(engine.logText());
        if (!engine.isRunning() && engine.exitCode() == null) {
            status.setText("Booting Sodioid… (long-press the app icon for the menu)");
            engine.start();
        } else if (engine.isRunning()) {
            status.setText("Running");
        } else {
            showExit(engine.exitCode());
        }
        scrollToEnd();
    }

    @Override
    protected void onPause() {
        if (engine != null) engine.removeListener(this);
        super.onPause();
    }

    @Override
    public void onLine(String line) {
        runOnUiThread(() -> {
            console.append(line + "\n");
            if (line.startsWith("[guest]")) status.setText(line + "   (tap: console)");
            // First guest frame: get the console out of the way.
            if (line.startsWith("[gpu] scanout 0 -> resource") && !line.contains("resource 0 "))
                scroll.setVisibility(android.view.View.GONE);
            scrollToEnd();
        });
    }

    @Override
    public void onExit(int code, String diagnosis) {
        runOnUiThread(() -> showExit(code));
    }

    private void showExit(Integer code) {
        boolean ok = engine.logText().contains("[guest] RESULT: ALL PASS");
        status.setText(ok ? "Guest self-test passed. Long-press the icon → Sodioid menu to copy the log."
                : "Stopped (code " + code + "). See diagnosis above. Long-press the icon → Sodioid menu.");
        console.setText(engine.logText());
        scrollToEnd();
    }

    private void scrollToEnd() { scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN)); }
}
