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
- **Google Play (optional, off by default)**: a GApps package (e.g.
  MindTheGapps for Android 17) installed into a profile's system image on
  request. Play Integrity will likely report an uncertified device, so some
  apps (banking, Wallet) may refuse to run.

## Android host constraints (verified)

- Guest processes start from `libumlstub.so` via `execve` (`stub_exe=`);
  executable memfds and files in app storage are blocked.
- Guest RAM is a memfd (executable mappings allowed).
- The app's seccomp policy is inherited by the kernel process. Only glibc's
  `rseq` and `set_robust_list` are blocked: startup sites are patched
  (`kernel/tools/android-syscall-fixup.py`), later ones hit a SIGSYS handler
  that returns -ENOSYS and logs the call. Tested by reproducing the exact
  AOSP policy in the test VM.

## App UI

- Tapping the icon boots straight into the default profile, fullscreen.
- Long-press icon: "Sodioid menu" shortcut to the home screen.
- Home screen: list of VM profiles (Profile 1, Profile 2, ...); tap to
  open, "⋮" per profile for its controls (start/stop, GPU, root, Google
  Play, RAM, image, logs).
- Bottom tabs: Home, Images (system images / GSIs to download), Settings.

## Phases

1. Kernel boots on the phone, boot log on screen. DONE on the razr (0.2.5).
2. Guest userspace runs natively under the trap mechanism. DONE on the razr: self-test all pass, syscall round trip 27 us (to optimise).
3. Android 17 boots to the screen (software rendering first).
4. GPU acceleration.
5. App shell: launches straight into Android, long-press shortcut to the home
   menu, error screen with logs, Magisk/KernelSU.
6. Sensor passthrough.

## Dev/test rig

No arm64 hardware here. Engine code is tested in an arm64 Linux VM
(qemu-system-aarch64) in the dev container, then on the phone.
