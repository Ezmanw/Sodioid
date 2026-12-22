#!/bin/bash
export PATH=/usr/sbin:/usr/bin:/sbin:/bin HOME=/tmp XDG_RUNTIME_DIR=/run
mount -t proc proc /proc; mount -t sysfs sys /sys; mount -t devtmpfs dev /dev
mount -t tmpfs tmp /tmp; mount -t tmpfs run /run; mkdir -p /dev/shm /dev/pts
T=$(sed 's/.*gtest=\([a-z0-9]*\).*/\1/' /proc/cmdline)
ls -la /dev/dri
case $T in
 cube) timeout 12 kmscube -M rgba 2>&1 | head -40 ;;
 info) EGL_PLATFORM=surfaceless timeout 30 eglinfo -B 2>&1 | head -40 ;;
 glmark) timeout 40 glmark2-es2-drm -b texture:duration=4 -b shadow:duration=4 -b desktop:duration=4 2>&1 | tail -20 ;;
 smp) /home/user/work/x86/smptest 3 ;;
 vs) python3 -I /home/user/work/x86/vsecho.py ;;
 net) python3 -I /home/user/work/x86/nettest.py ;;
 bpf) /home/user/work/x86/bpftest ;;
 wifi) python3 -I /home/user/work/x86/wifitest.py ;;
 bpfs) (for i in 1 2 3; do (for r in 1 2 3 4 5 6; do /home/user/work/x86/bpftest; sleep .5; done) & done; wait) | grep -E "failed: |FAIL|PASS" | sort | uniq -c | sort -rn | head -12 ;;
 ev) python3 -I /home/user/work/x86/evtest.py ;;
esac
echo "[guest] done $T"; echo o > /proc/sysrq-trigger; sleep 5
