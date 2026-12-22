#!/bin/bash
# mkandroid.sh <arch dir> <mesa lib dir>: cuttlefish image -> Kernarium-style plain GPT disks + ramdisk
set -e; A=$1; M=$2; cd /home/user/work/cf/$A
[ -f gen.cpio ] || { python3 ../../x86/bootimg.py boot init_boot.img gen.cpio; python3 ../../x86/bootimg.py vendor vendor_boot.img vend.cpio >/dev/null; }
[ -d v ] || fsck.erofs --extract=v --preserve --overwrite p/vendor_a.img >/dev/null 2>&1
FS=/tmp/claude-0/s/659739110222/scratchpad/ext/Kernarium/android/lineage-24/overlay/config/fstab.uml
sed 's/^\(.dev.block.by-name.[a-z_]* .* ext4 .*\),discard/\1/' $FS > fstab.uml
cp fstab.uml v/etc/fstab.uml; chmod 644 v/etc/fstab.uml
mkdir -p v/lib64/egl
cp $M/libEGL_mesa.so $M/libGLESv1_CM_mesa.so $M/libGLESv2_mesa.so v/lib64/egl/; cp $M/libgallium*.so v/lib64/; chmod 644 v/lib64/egl/*mesa* v/lib64/libgallium*
cat p/../fc 2>/dev/null >/dev/null || { mkdir -p sx; fsck.erofs --extract=sx --path=/ p/system_a.img >/dev/null 2>&1 || true; }
S=$(find sx -name plat_file_contexts | head -1); cat $S v/etc/selinux/vendor_file_contexts > fc
echo '/vendor/lib64/libgallium.*\.so u:object_r:same_process_hal_file:s0
/vendor/lib64/egl/.*mesa\.so u:object_r:same_process_hal_file:s0' >> fc
# HALs that need cuttlefish's own virtio-console devices
for x in com.android.hardware.uwb com.google.cf.light com.google.cf.bt com.android.hardware.nfc com.google.cf.nfc com.google.cf.oemlock com.android.hardware.threadnetwork com.google.cf.rild com.android.hardware.gnss com.google.cf.confirmationui com.android.hardware.secure_element com.android.hardware.weaver.cf com.google.cf.ir com.google.cf.wifi com.google.cf.wpa_supplicant com.android.hardware.wifi com.google.emulated.camera.provider.hal com.google.emulated.camera.provider.hal.v4l2 com.google.emulated.camera.provider.hal.fastscenecycle; do rm -f v/apex/$x.apex; done
rm -f v/etc/init/android.hardware.sensors-service-multihal.rc v/etc/init/seriallogging.rc
rm -f vendor.img; mkfs.erofs -zlz4 --mount-point=/vendor --file-contexts=fc vendor.img v 2>&1 | tail -1
rm -rf rd; mkdir rd; (cd rd && cpio -idm --quiet < ../vend.cpio; rm -rf lib/modules; mkdir -p first_stage_ramdisk/system/etc; cp ../fstab.uml first_stage_ramdisk/system/etc/; find . | cpio -o -H newc --quiet) > r1.cpio; cat r1.cpio gen.cpio > ramdisk.img
gpt() { out=$1; shift; rm -f $out; sz=34; for x; do f=${x#*:}; n=$(( ($(stat -c %s $f)+1048575)/1048576 )); sz=$((sz+n)); done; truncate -s ${sz}M $out; s=2048
 args=(); i=1; for x; do f=${x#*:}; n=$(( ($(stat -c %s $f)+1048575)/1048576*2048 )); args+=(-n $i:$s:$((s+n-1)) -c $i:${x%%:*}); dd if=$f of=$out bs=1M seek=$((s/2048)) conv=notrunc,sparse status=none; s=$((s+n)); i=$((i+1)); done; sgdisk -a 1 "${args[@]}" $out >/dev/null; }
gpt system.disk system:p/system_a.img system_ext:p/system_ext_a.img product:p/product_a.img vendor:vendor.img odm:p/odm_a.img
truncate -s 1M misc.i; truncate -s 16M meta.i; mkfs.ext4 -q -F meta.i; rm -f ud.i; truncate -s 6G ud.i; mkfs.ext4 -q -F -O casefold,quota,project -E encoding=utf8 -I 512 ud.i
gpt data.disk misc:misc.i metadata:meta.i userdata:ud.i; rm -f ud.i; ls -lsh system.disk data.disk ramdisk.img
