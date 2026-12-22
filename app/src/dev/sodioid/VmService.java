package dev.sodioid;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

/** Tells the phone that the VM is in use, so it isn't killed while another app is in front. */
public class VmService extends Service {
    /** Stopping before startForeground() ran would crash the app: then the service stops itself. */
    private static boolean up, wanted;

    static synchronized void start(Context c) {
        wanted = true;
        try { c.startForegroundService(new Intent(c, VmService.class)); }
        catch (RuntimeException e) { android.util.Log.w("sodioid", "keep-alive service: " + e); }
    }

    static synchronized void stop(Context c) {
        wanted = false;
        if (up) c.stopService(new Intent(c, VmService.class));
        up = false;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("vm", "VM running", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "vm")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Android is running in Sodioid")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, VmActivity.class),
                        PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true).build();
        try {
            startForeground(1, n);
            synchronized (VmService.class) {
                up = wanted;
                if (!wanted) stopSelf();
            }
        }
        catch (RuntimeException e) { android.util.Log.w("sodioid", "keep-alive service: " + e); stopSelf(); }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
