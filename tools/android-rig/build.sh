#!/bin/sh
# build.sh <gpu_core.c> <out>
G=/home/user/Sodioid/gpu; P=${PFX:-/home/user/work/x86/prefix}; L=$G/third_party/libvhost-user
gcc -O2 -g -D_GNU_SOURCE -DSODIOID_VIRGL -w -I$G -I$L -I$L/include -I$G/third_party -I$P/include -I$P/include/virgl -I/home/user/work/x86/virglrenderer/src \
 -o $2 $1 $G/gpu_present.c $G/gpu_main_linux.c $L/libvhost-user.c $P/lib/libvirglrenderer.a $P/lib/libepoxy.a -lEGL -lGLESv2 -ldrm -lgbm -lm -ldl -lpthread
