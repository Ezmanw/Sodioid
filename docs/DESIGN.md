# Sodioid engine design

Measured on the target phone: see `probe-razr60ultra.txt`.

## Approach

User-Mode Linux (UML), arm64, running on an Android host, no root.

- **Kernel**: Linux 6.18 built `ARCH=um SUBARCH=arm64`, reusing Kernarium's
  arm64 UML architecture patches (GPL-2.0). Kernarium supports only a Darwin
  host; Sodioid adds the missing piece: an **arm64 `os-Linux` host** so the
  kernel runs as an ordinary Android process.
- **Guest userspace runs natively** on the CPU, one host process per guest
  address space (classic UML design). Guest processes are started from a
  bundled stub executable (probe E1) so they get a clean address space.
  Syscalls are caught with seccomp `RET_TRAP` (probe C1, ~2.7 us/call) and
  handed to the kernel; `PTRACE_SYSEMU` (C3) is the fallback.
  Guest RAM is a memfd mapped into each guest process (M1).
  No instruction emulation at all, unlike Andarium's interpreter.
- **Guest**: LineageOS 24 / Android 17, starting from Kernarium's Android
  image; 4 KiB pages match the host. 39-bit guest VA matches host.
- **GPU**: virtio-gpu in the guest, host side on Adreno 830 Vulkan 1.3 via
  AHardwareBuffer + external fd (no dma_buf on host). Venus or gfxstream,
  decided in the GPU phase.
- **Display**: fullscreen SurfaceView at 1224x2992, cutout path passed to the
  guest's display cutout config so guest apps avoid the camera.
- **Root in guest**: Magisk/KernelSU patched into the guest boot image.

## Phases

1. Kernel boots on the phone, boot log on screen (debug console).
2. Guest userspace: busybox shell running natively under the trap mechanism.
3. Android 17 boots to the screen (software rendering first).
4. GPU acceleration.
5. App shell: launches straight into Android, long-press shortcut to the home
   menu, error screen with logs, Magisk/KernelSU.
6. Sensor passthrough.

## Dev/test rig

No arm64 hardware here. Engine code is tested in an arm64 Linux VM
(qemu-system-aarch64) in the dev container, then on the phone.
