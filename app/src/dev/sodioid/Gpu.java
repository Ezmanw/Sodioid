package dev.sodioid;

import android.view.Surface;

/** The virtio-gpu backend (native, libsodioidgpu.so) that the guest kernel draws through. */
final class Gpu {
    static { System.loadLibrary("sodioidgpu"); }

    private Gpu() { }

    /** Listen on the socket the kernel connects to; serves on a native thread. */
    static native int nativeStart(Engine engine, String socketPath, int width, int height, boolean allow3d);

    /** Where guest frames are drawn; null while the view is gone. */
    static native void nativeSetSurface(Surface surface);

    static native long nativeFrames();

    /** The guest's touchscreen and side keys (virtio id 18); returns 0 or -errno. */
    static native int nativeStartInput(String touchSocket, String keySocket);

    static final int MOVE = 0, DOWN = 1, UP = 2, CANCEL = 3;
    /** Coordinates 0..32767 on both axes, slots 0..9. */
    static native void nativeTouch(int slot, int x, int y, int action);

    /** A Linux key code. */
    static native void nativeKey(int code, boolean pressed);
    static final int KEY_VOLUMEDOWN = 114, KEY_VOLUMEUP = 115, KEY_BACK = 158;

    /** The private channel to services inside the guest (virtio id 19); 0 or -errno. */
    static native int nativeStartVsock(String socket);
    /** The guest's network card (virtio id 1); 0 or -errno. */
    static native int nativeStartNet(String socket);
    /** A stream socket to a port in the guest, or -1 if the guest isn't up. */
    static native int nativeVsockConnect(int port);
}
