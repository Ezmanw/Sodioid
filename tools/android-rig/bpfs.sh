#!/bin/bash
# bpfs.sh : 8 map writers at once on 4 CPUs, on a loaded host
O=/tmp/claude-0/s/659739110222/scratchpad/x-bpf; mkdir -p $O
for i in 1 2 3; do timeout 110 yes > /dev/null & done
timeout -k 3 110 ../umlx/linux mem=3G ncpus=4 root=/dev/root rootfstype=hostfs rootflags=/ ro init=/home/user/work/x86/init.sh gtest=bpfs seccomp=on uml_dir=$O con=null con0=null,fd:1 > $O/stress.log 2>&1 </dev/null
pkill -x yes; grep -E "\[bpf\]|done|BUG|WARN" $O/stress.log
