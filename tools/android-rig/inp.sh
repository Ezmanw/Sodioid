#!/bin/bash
cd /home/user/work/x86; O=/tmp/claude-0/s/659739110222/scratchpad/x-inp; rm -rf $O; mkdir -p $O/uml
( for i in $(seq 200); do grep -q READY $O/guest.log 2>/dev/null && break; sleep .1; done; sleep .5
  echo "d 0 100 200"; echo "d 1 30000 31000"; echo "m 0 150 250"; echo "u 0 150 250"; echo "c 1 0 0"; echo "u 5 1 1"; echo "k 158 1"; echo "k 158 0"
  sleep 1; echo "d 0 1 1"; for i in $(seq 2 1500); do echo "m 0 $i $i"; done; echo "u 0 0 0"; sleep 3 ) | timeout 60 ./input-test $O/t.sock $O/k.sock > $O/in.log 2>&1 &
sleep .5
timeout 40 ../umlx/linux mem=1G root=/dev/root rootfstype=hostfs rootflags=/ ro init=/home/user/work/x86/init.sh gtest=ev seccomp=on uml_dir=$O/uml con=null con0=null,fd:1 virtio_uml.device=$O/t.sock:18 virtio_uml.device=$O/k.sock:18 > $O/guest.log 2>&1 </dev/null
grep -E "^(DEV|  abs)|virtio|Unable" $O/guest.log; grep ^EV $O/guest.log | head -56 | paste -sd' ' | sed 's/EV //g'; echo "moves: $(grep -c '0x35' $O/guest.log)  last: $(grep '0x35' $O/guest.log | tail -1)"; tail -3 $O/guest.log | cut -c1-150; cat $O/in.log | head
