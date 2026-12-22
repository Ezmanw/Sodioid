#!/bin/bash
# runa.sh <gpu binary> <tag> <seconds> : boot real Android (x86_64) in UML against the backend
cd /home/user/work/x86; I=/home/user/work/cf/x86_64; O=/tmp/claude-0/s/659739110222/scratchpad/a-$2; mkdir -p $O/uml; rm -f $O/*.ppm $O/*.log $O/g.sock
[ -n "$KEEP" ] || cp --sparse=always $I/data.disk $O/data.disk
export SODIOID_EGL_LIB=libEGL.so.1 LIBGL_ALWAYS_SOFTWARE=1
timeout $3 ./$1 $O/g.sock 720 1280 $O > $O/gpu.log 2>&1 & G=$!
for i in $(seq 50); do [ -S $O/g.sock ] && break; sleep .1; done
env -u LIBGL_ALWAYS_SOFTWARE TMPDIR=/dev/shm timeout -k 3 $3 ../umlx/linux mem=5G ubd0r=$I/system.disk ubd1=$O/data.disk initrd=$I/ramdisk.img init=/init \
 androidboot.hardware=cutf_cvm androidboot.fstab_suffix=uml androidboot.force_normal_boot=1 androidboot.boot_devices=uml-blkdev.0,uml-blkdev.1 \
 androidboot.slot_suffix=_a androidboot.selinux=${SEL:-permissive} androidboot.serialconsole=0 androidboot.hypervisor.vm.supported=0 androidboot.hypervisor.protected_vm.supported=0 \
 androidboot.vendor.apex.com.android.hardware.graphics.composer=com.android.hardware.graphics.composer.drm_hwcomposer \
 androidboot.vendor.apex.com.android.hardware.keymint=com.android.hardware.keymint.rust_nonsecure androidboot.vendor.apex.com.android.hardware.gatekeeper=com.android.hardware.gatekeeper.nonsecure \
 androidboot.vendor.apex.com.google.cf.vulkan=none androidboot.vendor.apex.com.google.emulated.camera.provider.hal=none \
 androidboot.hardware.gralloc=minigbm androidboot.hardware.hwcomposer=drm_hwcomposer androidboot.hardware.hwcomposer.display_finder_mode=drm androidboot.hardware.hwcomposer.display_framebuffer_format=rgba \
 androidboot.hardware.egl=${EGLN:-mesa} androidboot.opengles.version=196610 androidboot.cpuvulkan.version=0 androidboot.hardware.guest_hwui_renderer=skiagl androidboot.hardware.guest_disable_renderer_preload=false \
 androidboot.uml_bpf_interpreter=1 androidboot.setupwizard_mode=DISABLED androidboot.serialno=umltest androidboot.verifiedbootstate=orange androidboot.vbmeta.device_state=unlocked androidboot.flash.locked=0 androidboot.lcd_density=320 \
 printk.devkmsg=on audit=0 loop.max_part=7 seccomp=on uml_dir=$O/uml con=null con0=null,fd:1 virtio_uml.device=$O/g.sock:16 $UARGS > $O/guest.log 2>&1 </dev/null
echo "uml exit $?" >> $O/guest.log; kill $G 2>/dev/null
