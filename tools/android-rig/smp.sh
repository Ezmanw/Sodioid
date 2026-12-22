#!/bin/bash
# smp.sh <kernel> <cpus> [secs per test]
O=/tmp/claude-0/s/659739110222/scratchpad/x-smp$2; rm -rf $O; mkdir -p $O/uml
timeout -k 3 ${T:-100} $1 mem=1G root=/dev/root rootfstype=hostfs rootflags=/ ro init=/home/user/work/x86/init.sh gtest=smp seccomp=on uml_dir=$O/uml con=null con0=null,fd:1 ncpus=$2 > $O/guest.log 2>&1 </dev/null
echo "== ncpus=$2 exit $?"; grep -vE "^\[ .*(T1\]|T0\])" $O/guest.log | tail -25; grep -E "BUG|WARN|panic|Oops|rcu:|stall" $O/guest.log | head
