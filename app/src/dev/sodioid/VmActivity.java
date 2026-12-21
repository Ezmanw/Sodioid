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

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        UiUtil.goFullscreen(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        scroll = new ScrollView(this);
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
        setContentView(root);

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

    @Override
    protected void onResume() {
        super.onResume();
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
        engine.removeListener(this);
        super.onPause();
    }

    @Override
    public void onLine(String line) {
        runOnUiThread(() -> {
            console.append(line + "\n");
            if (line.startsWith("[guest]")) status.setText(line);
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
