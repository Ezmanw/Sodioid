#!/bin/bash
# cut.sh <gpu binary> <secs> : Android with a camera cutout; opens quick settings; /…/a-cut/shot*.ppm
cd /home/user/work/x86; S=/tmp/claude-0/s/659739110222/scratchpad; O=$S/a-cut; mkdir -p $O; rm -f $O/*
(timeout -k 3 $2 ./vsproxy $O/v.sock > $O/vsproxy.log 2>&1 &); sleep .3; mv $O/v.sock $S/v.sock 2>/dev/null
(UARGS="ncpus=4 androidboot.kernarium.adb_auth=0 virtio_uml.device=$S/v.sock:19" ./runa-order.sh $1 cut $2 &) 
sh_() { timeout 25 java -cp adbt/out dev.sodioid.S "$1" 2>&1 | grep -v "Picked up"; }
for i in $(seq 400); do sleep 5; [ "$(sh_ 'getprop sys.boot_completed')" = 1 ] && break; done; echo "booted after $((i*5))s"
sh_ "pm disable-user com.android.setupwizard; sync"; echo BOOTED
sh_ "cmd overlay list | grep -i 'cutout\|rounded'; settings put system screen_off_timeout 2147483647; cmd overlay enable-exclusive --category com.android.internal.display.cutout.emulation.hole; wm dismiss-keyguard"
sleep 12; cp $O/frame.ppm $O/shot1.ppm; sh_ "cmd statusbar expand-settings; sleep 6; screencap -p /data/local/tmp/s.png; dumpsys SurfaceFlinger | grep -iE 'ScreenDecor|composition|cach|client' | head -30"; sleep 2; cp $O/frame.ppm $O/shot2.ppm
sh_ "$CMD"
