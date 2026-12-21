package dev.sodioid;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** The app's home menu, reached by long-pressing the icon. */
public class MenuActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Engine engine = Engine.get(this);

        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(Color.rgb(0x1e, 0x17, 0x12));
        l.setPadding(48, 200, 48, 48);

        TextView title = new TextView(this);
        title.setText("Sodioid");
        title.setTextSize(28);
        title.setTextColor(Color.rgb(0xf6, 0xb0, 0x7a));
        l.addView(title);

        TextView state = new TextView(this);
        state.setTextColor(Color.rgb(0xee, 0xe4, 0xd8));
        state.setPadding(0, 8, 0, 32);
        state.setText(engine.isRunning() ? "VM running"
                : engine.exitCode() == null ? "VM not started" : "VM stopped (code " + engine.exitCode() + ")");
        l.addView(state);

        l.addView(button("Open VM", () -> { startActivity(new Intent(this, VmActivity.class)); finish(); }));
        ImageStore store = new ImageStore(this);
        if (store.installed()) {
            l.addView(button("Run engine self-test", () -> {
                engine.stop();
                new Thread(() -> {
                    for (int i = 0; i < 50 && engine.isRunning(); i++) {
                        try { Thread.sleep(100); } catch (InterruptedException ignored) { }
                    }
                    runOnUiThread(() -> { engine.start(false); startActivity(new Intent(this, VmActivity.class)); finish(); });
                }).start();
            }));
        }
        android.widget.Button mobile = button("", null);
        Runnable label = () -> mobile.setText("Image downloads on mobile data: " + (store.allowMobileData() ? "allowed" : "off (Wi-Fi only)"));
        label.run();
        mobile.setOnClickListener(v -> { store.setAllowMobileData(!store.allowMobileData()); label.run(); });
        l.addView(mobile);
        if (store.installed() || store.dir.exists()) {
            l.addView(button("Delete LineageOS image (frees storage)", () -> {
                if (engine.isRunning()) { Toast.makeText(this, "Stop the VM first", Toast.LENGTH_SHORT).show(); return; }
                store.delete();
                Toast.makeText(this, "Image deleted", Toast.LENGTH_SHORT).show();
                recreate();
            }));
        }
        l.addView(button("Restart VM", () -> {
            engine.stop();
            new Thread(() -> {
                for (int i = 0; i < 50 && engine.isRunning(); i++) {
                    try { Thread.sleep(100); } catch (InterruptedException ignored) { }
                }
                runOnUiThread(() -> { engine.start(); startActivity(new Intent(this, VmActivity.class)); finish(); });
            }).start();
        }));
        l.addView(button("Copy boot log", () -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Sodioid log", engine.shortLog()));
            Toast.makeText(this, "Log copied (diagnosis + end of the log)", Toast.LENGTH_SHORT).show();
        }));
        l.addView(button("Copy full boot log", () -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Sodioid log", engine.logText()));
            Toast.makeText(this, "Full log copied (may be too long to paste)", Toast.LENGTH_SHORT).show();
        }));
        l.addView(button("Copy last crash report", () -> {
            String c = CrashLog.peekLast(this);
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Sodioid crash", c == null ? "no crash recorded" : c));
            Toast.makeText(this, c == null ? "No crash recorded" : "Crash report copied", Toast.LENGTH_SHORT).show();
        }));
        l.addView(button("Share boot log", () -> {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, engine.logText());
            startActivity(Intent.createChooser(i, "Share Sodioid log"));
        }));

        TextView soon = new TextView(this);
        soon.setTextColor(Color.rgb(0x9a, 0x8e, 0x82));
        soon.setPadding(0, 40, 0, 0);
        soon.setText("Coming next: Android 17 guest, GPU acceleration, guest root (Magisk/KernelSU), "
                + "optional Google Play, sensors.");
        l.addView(soon);
        setContentView(l);
        UiUtil.goFullscreen(this);
    }

    private Button button(String text, Runnable r) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        if (r != null) b.setOnClickListener(v -> r.run());
        return b;
    }
}
