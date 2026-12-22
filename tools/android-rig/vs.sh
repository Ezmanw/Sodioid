#!/bin/bash
cd /home/user/work/x86; O=/tmp/claude-0/s/659739110222/scratchpad/x-vs; rm -rf $O; mkdir -p $O/uml
timeout 35 ./vst $O/v.sock > $O/host.log 2>&1 & sleep .4
timeout 35 ./linux-smp mem=512M ncpus=2 root=/dev/root rootfstype=hostfs rootflags=/ ro init=/home/user/work/x86/init.sh gtest=vs seccomp=on uml_dir=$O/uml con=null con0=null,fd:1 virtio_uml.device=$O/v.sock:19 > $O/guest.log 2>&1 </dev/null
cat $O/host.log | head -30; grep -iE "vsock|cid|Trace|Error" $O/guest.log | tail -5
