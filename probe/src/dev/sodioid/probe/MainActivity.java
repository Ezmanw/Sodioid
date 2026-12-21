package dev.sodioid.probe;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;

public class MainActivity extends Activity {
    static { System.loadLibrary("probe"); }

    static native String runNative(String filesDir, String nativeLibDir);

    private TextView text;
    private LinearLayout root;
    private String displayReport = "";
    private String nativeReport = "(running...)";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Fullscreen, draw into the camera cutout area.
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(lp);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(0x1e, 0x17, 0x12));

        TextView title = new TextView(this);
        title.setText("Sodioid device probe");
        title.setTextColor(Color.rgb(0xf6, 0xb0, 0x7a));
        title.setTextSize(20);
        title.setPadding(0, 0, 0, 12);
        root.addView(title);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.START);
        buttons.addView(button("Run again", v -> run()));
        buttons.addView(button("Copy", v -> copy()));
        buttons.addView(button("Share", v -> share()));
        root.addView(buttons);

        ScrollView sv = new ScrollView(this);
        text = new TextView(this);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(11);
        text.setTextColor(Color.rgb(0xee, 0xe4, 0xd8));
        text.setTextIsSelectable(true);
        sv.addView(text);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            describeDisplay(insets);
            DisplayCutout dc = insets.getDisplayCutout();
            int l = 24, t = 24, r = 24, bt = 24;
            if (dc != null) {
                l += dc.getSafeInsetLeft(); t += dc.getSafeInsetTop();
                r += dc.getSafeInsetRight(); bt += dc.getSafeInsetBottom();
            }
            v.setPadding(l, t, r, bt);
            return insets;
        });
        run();
    }

    private Button button(String label, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setOnClickListener(l);
        return btn;
    }

    private void describeDisplay(WindowInsets insets) {
        StringBuilder sb = new StringBuilder();
        sb.append("== Device ==\n");
        sb.append("model: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
          .append(" (").append(Build.DEVICE).append(")\n");
        if (Build.VERSION.SDK_INT >= 31) sb.append("SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n');
        sb.append("Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT)
          .append("), patch ").append(Build.VERSION.SECURITY_PATCH).append('\n');
        sb.append("build: ").append(Build.FINGERPRINT).append('\n');
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        sb.append("RAM: ").append(mi.totalMem >> 20).append(" MiB total, ")
          .append(mi.availMem >> 20).append(" MiB free; app heap class ")
          .append(am.getLargeMemoryClass()).append(" MiB\n");
        sb.append("targetSdk: ").append(getApplicationInfo().targetSdkVersion).append('\n');

        sb.append("\n== Display ==\n");
        Display d = getWindowManager().getDefaultDisplay();
        if (Build.VERSION.SDK_INT >= 30) {
            Rect bounds = getWindowManager().getCurrentWindowMetrics().getBounds();
            sb.append("window: ").append(bounds.width()).append('x').append(bounds.height()).append('\n');
        }
        sb.append("refresh: ").append(d.getRefreshRate()).append(" Hz; supported:");
        for (Display.Mode m : d.getSupportedModes())
            sb.append(' ').append(m.getPhysicalWidth()).append('x').append(m.getPhysicalHeight())
              .append('@').append(Math.round(m.getRefreshRate()));
        sb.append('\n');
        sb.append("density: ").append(getResources().getDisplayMetrics().densityDpi).append(" dpi\n");
        DisplayCutout dc = insets.getDisplayCutout();
        if (dc == null) {
            sb.append("cutout: none reported\n");
        } else {
            sb.append("cutout safe insets L/T/R/B: ").append(dc.getSafeInsetLeft()).append('/')
              .append(dc.getSafeInsetTop()).append('/').append(dc.getSafeInsetRight()).append('/')
              .append(dc.getSafeInsetBottom()).append('\n');
            for (Rect r : dc.getBoundingRects()) sb.append("cutout rect: ").append(r.toShortString()).append('\n');
            if (Build.VERSION.SDK_INT >= 31 && dc.getCutoutPath() != null)
                sb.append("cutout path: available (exact shape can be passed to guest)\n");
        }
        displayReport = sb.toString();
        render();
    }

    private void run() {
        nativeReport = "(running native tests...)";
        render();
        final String files = getFilesDir().getAbsolutePath();
        final String libs = getApplicationInfo().nativeLibraryDir;
        new Thread(() -> {
            String r;
            try {
                r = runNative(files, libs);
            } catch (Throwable t) {
                r = "native probe crashed: " + Log.getStackTraceString(t);
            }
            final String res = r;
            runOnUiThread(() -> { nativeReport = res; render(); save(); });
        }).start();
    }

    private String full() {
        return displayReport + "\n== Engine checks ==\n" + nativeReport;
    }

    private void render() { text.setText(full()); }

    private void save() {
        try {
            File f = new File(getExternalFilesDir(null), "probe-report.txt");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(full().getBytes()); }
        } catch (Exception ignored) { }
    }

    private void copy() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("Sodioid probe", full()));
        Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show();
    }

    private void share() {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, full());
        startActivity(Intent.createChooser(i, "Share probe report"));
    }
}
