#!/bin/bash
O=/tmp/claude-0/s/659739110222/scratchpad/a-$1; echo "boots: $(grep -c 'Linux version' $O/guest.log)  frames: $(ls $O/f0*.ppm 2>/dev/null | tail -1)"
grep -vE "Mesa says|scanout 0 -> resource|GL as lib|^sodioid-gpu: frame [0-9]*50 |frame [0-9]*00 " $O/gpu.log | sed 's/0x[0-9a-f]*/X/g' | uniq -c | tail -${2:-14} | cut -c1-200
echo ---; tail -1 $O/guest.log | cut -c1-200
grep -E "Abort message|Fatal signal|exited with status [1-9]|received signal|reboot_on_failure|boot_completed|bootanim|FATAL EXC|avc.*denied.*dri" $O/guest.log | cut -c1-230 | awk '{k=$0; sub(/^[^:]*\]/,"",k);gsub(/[0-9]+/,"",k); if(!s[k]++)print}' | tail -${2:-14}
