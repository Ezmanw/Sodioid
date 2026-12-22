#!/bin/bash
# run.sh <old|new> <test> : boots the UML guest against the backend, saves last frame
cd /home/user/work/x86; O=/tmp/claude-0/s/659739110222/scratchpad/x-$1-$2; rm -rf $O; mkdir -p $O/uml
export SODIOID_EGL_LIB=libEGL.so.1 LIBGL_ALWAYS_SOFTWARE=1 EGL_LOG_LEVEL=warning
timeout 80 ./gpu-$1 $O/g.sock 720 1280 $O > $O/gpu.log 2>&1 & G=$!
for i in $(seq 50); do [ -S $O/g.sock ] && break; sleep .1; done
env -u LIBGL_ALWAYS_SOFTWARE timeout -k 3 70 ../umlx/linux mem=2G root=/dev/root rootfstype=hostfs rootflags=/ ro init=/home/user/work/x86/init.sh gtest=$2 seccomp=on uml_dir=$O/uml con=null con0=null,fd:1 virtio_uml.device=$O/g.sock:16 $UARGS > $O/guest.log 2>&1 </dev/null
kill $G 2>/dev/null; wait $G 2>/dev/null
[ -f $O/frame.ppm ] && python3 -c "
from PIL import Image; im=Image.open('$O/frame.ppm'); print('frame',im.size,'colours',len(im.getcolors(1<<24) or []),'mean',[round(sum(i*c for i,c in enumerate(im.histogram()[k*256:k*256+256]))/(im.size[0]*im.size[1])) for k in range(3)]); im.save('$O/frame.png')"
