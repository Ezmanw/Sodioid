package dev.sodioid;

import android.app.Activity;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

final class UiUtil {
    private UiUtil() { }

    private static int systemDimen(Activity a, String name) {
        int id = a.getResources().getIdentifier(name, "dimen", "android");
        return id == 0 ? 0 : a.getResources().getDimensionPixelSize(id);
    }

    /**
     * The phone's cutout and corners for the guest: {top, rt, rb, pad}, top being "-" or "x,y,w,h" with x
     * from the centre. The guest's screen has the phone's pixels.
     */
    static String[] edges(Activity a) {
        android.view.Display d = a.getDisplay();
        if (d == null || d.getRotation() != android.view.Surface.ROTATION_0) return null;
        android.graphics.Point size = new android.graphics.Point();
        d.getRealSize(size);
        int[] r = new int[4];
        for (int i = 0; i < 4; i++) {       // top left, top right, bottom right, bottom left
            android.view.RoundedCorner c = d.getRoundedCorner(i);
            r[i] = c == null ? 0 : c.getRadius();
        }
        int rt = Math.max(r[0], r[1]), rb = Math.max(r[2], r[3]), most = Math.max(rt, rb);
        int pad = Math.min(most, Math.max(systemDimen(a, "rounded_corner_content_padding"), Math.round(most * 0.3f)));
        String top = "-";
        android.view.DisplayCutout cut = d.getCutout();
        android.graphics.Rect t = cut == null ? null : cut.getBoundingRectTop();
        if (t != null && !t.isEmpty()) {
            // Reaching down to the phone's own status bar height, so that the guest's bar is as tall
            int h = Math.max(t.bottom, systemDimen(a, "status_bar_height")) - t.top;
            int w = Math.max(t.width(), h);
            top = (t.centerX() - size.x / 2) + "," + t.top + "," + w + "," + h;
        }
        return new String[] {top, "" + rt, "" + rb, "" + pad};
    }

    /** True fullscreen: hide system bars and draw into the camera cutout. */
    static void goFullscreen(Activity a) {
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        a.getWindow().setAttributes(lp);
        if (Build.VERSION.SDK_INT >= 30) {
            // The decor view must exist before asking for the insets
            // controller, otherwise Android 11+ throws a NullPointerException.
            a.getWindow().getDecorView();
            a.getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = a.getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }
}
