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
        android.widget.Button quiet = button("", null);
        Runnable ql = () -> quiet.setText("Do Not Disturb while the VM is open: " + (!QuietMode.enabled(this) ? "off"
                : QuietMode.allowed(this) ? "on" : "needs permission (tap)"));
        ql.run();
        quiet.setOnClickListener(v -> {
            if (QuietMode.enabled(this) && QuietMode.allowed(this)) QuietMode.setEnabled(this, false);
            else {
                QuietMode.setEnabled(this, true);
                if (!QuietMode.allowed(this))
                    startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            }
            ql.run();
        });
        l.addView(quiet);
        android.content.SharedPreferences pr = getSharedPreferences("sodioid", MODE_PRIVATE);
        android.widget.Button cpus = button("", null);
        Runnable cl = () -> cpus.setText("CPU cores: " + (pr.getInt("cpus", 0) == 0 ? "automatic" : pr.getInt("cpus", 0)) + " (applies on restart)");
        cl.run();
        cpus.setOnClickListener(v -> {
            int[] steps = {0, 1, 2, 4, 6, 8};
            int at = 0;
            for (int i = 0; i < steps.length; i++) if (steps[i] == pr.getInt("cpus", 0)) at = i;
            pr.edit().putInt("cpus", steps[(at + 1) % steps.length]).apply();
            cl.run();
        });
        l.addView(cpus);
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
        soon.setText("Coming next: internet, sound, guest root (Magisk/KernelSU), optional Google Play, sensors.\n"
                + "The VM's files are in your Files app, under Sodioid.");
        l.addView(soon);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Color.rgb(0x1e, 0x17, 0x12));
        sv.addView(l);
        setContentView(sv);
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
