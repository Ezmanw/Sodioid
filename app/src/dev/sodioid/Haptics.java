package dev.sodioid;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Plays the guest's vibrations on the phone (Kernarium's "AHV1" stream, vsock port 5557). */
final class Haptics {
    private static final int PORT = 5557;
    private static final int PLAY = 1, INTENSITY = 2, STOP = 3, ACK = 16;
    private final Vibrator vibrator;

    Haptics(Context c) {
        vibrator = ((VibratorManager) c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)).getDefaultVibrator();
    }

    /** Serves one connection; returns when it ends. True if the guest ever sent something. */
    boolean serve() {
        int raw = Gpu.nativeVsockConnect(PORT);
        if (raw < 0) return false;
        boolean any = false;
        ParcelFileDescriptor fd = ParcelFileDescriptor.adoptFd(raw);
        try (DataInputStream in = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd));
             OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd.dup())) {
            byte[] head = new byte[8];
            for (;;) {
                in.readFully(head);
                ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
                if (h.getInt() != 0x31564841) return any;       // "AHV1"
                int type = h.getShort(), len = h.getShort();
                if (len < 8 || len > 4096) return any;
                byte[] p = new byte[len];
                in.readFully(p);
                any = true;
                ByteBuffer b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN);
                int result = 0;
                try {
                    if (type == PLAY) play(b);
                    else if (type == STOP) vibrator.cancel();
                    else if (type != INTENSITY) return any;
                } catch (RuntimeException e) {
                    result = 2;
                }
                ByteBuffer a = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN);
                a.putInt(0x31564841).putShort((short) ACK).putShort((short) 9)
                        .putInt(b.getInt(4)).putInt(0).put((byte) result);
                out.write(a.array());
            }
        } catch (IOException e) {
            return any;
        }
    }

    private void play(ByteBuffer b) {
        int count = b.getShort(2) & 0xffff;
        List<Long> times = new ArrayList<>();
        List<Integer> amps = new ArrayList<>();
        VibrationEffect.Composition comp = null;
        VibrationEffect predefined = null;
        long at = 0;
        for (int i = 0, o = 8; i < count && o + 20 <= b.capacity(); i++, o += 20) {
            int kind = b.get(o), code = b.get(o + 1) & 0xff;
            long start = b.getInt(o + 4) & 0xffffffffL, len = b.getInt(o + 8) & 0xffffffffL;
            float strength = b.getFloat(o + 12);
            if (kind == 2) {
                predefined = VibrationEffect.createPredefined(
                        code == 1 ? VibrationEffect.EFFECT_DOUBLE_CLICK
                        : code == 2 || code == 4 || code == 21 ? VibrationEffect.EFFECT_TICK
                        : code == 3 || code == 5 ? VibrationEffect.EFFECT_HEAVY_CLICK
                        : VibrationEffect.EFFECT_CLICK);
                continue;
            }
            if (kind == 1) {
                if (code == 0) continue;
                if (vibrator.areAllPrimitivesSupported(code)) {
                    if (comp == null) comp = VibrationEffect.startComposition();
                    comp.addPrimitive(code, strength, (int) Math.min(10000, Math.max(0, start - at)));
                    at = start + vibrator.getPrimitiveDurations(code)[0];
                    continue;
                }
                len = Math.max(10, Math.min(len, 30));
            }
            len = Math.min(len, 60000);
            if (len <= 0) continue;
            if (start > at) { times.add(start - at); amps.add(0); at = start; }
            times.add(len);
            amps.add(Math.max(1, Math.min(255, Math.round(strength * 255))));
            at += len;
        }
        VibrationEffect e = comp != null ? comp.compose() : predefined;
        if (e == null) {
            if (times.isEmpty()) return;
            long[] t = new long[times.size()];
            int[] a = new int[t.length];
            for (int i = 0; i < t.length; i++) { t[i] = times.get(i); a[i] = amps.get(i); }
            e = VibrationEffect.createWaveform(t, a, -1);
        }
        if (android.os.Build.VERSION.SDK_INT >= 33)
            vibrator.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA));
        else vibrator.vibrate(e);
    }
}
