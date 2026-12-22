#!/bin/bash
# net.sh : libslirp network card against the x86 kernel (DHCP, DNS, transfers, closed doors)
cd /home/user/work/x86; O=/tmp/claude-0/s/659739110222/scratchpad/x-net; rm -rf $O; mkdir -p $O/uml; H=$(hostname -I | cut -d' ' -f1)
timeout 60 python3 -I nethost.py $H > $O/srv.log 2>&1 &
RIG_DNS=127.0.0.7 timeout 60 ./netd $O/n.sock > $O/host.log 2>&1 & sleep .5
timeout -k 3 55 ../umlx/linux mem=512M ncpus=2 root=/dev/root rootfstype=hostfs rootflags=/ ro init=$PWD/init.sh gtest=wifi nethost=$H seccomp=on uml_dir=$O/uml con=null con0=null,fd:1 virtio_uml.device=$O/n.sock:1 > $O/guest.log 2>&1 </dev/null
cat $O/host.log $O/srv.log | head -40; grep -E "\[net\]|\[guest\]|Error|File|Traceback" $O/guest.log
