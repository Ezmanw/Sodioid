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
}
