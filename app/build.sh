#!/usr/bin/env bash
# Builds the Sodioid APK with the plain SDK/NDK tools (no Gradle).
# Needs the kernel built first: ../kernel/build.sh -> ../kernel/out/{linux,stub_exe}
# and the guest test init: aarch64-linux-gnu-gcc -static (see guestinit.c).
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-/opt/android-sdk}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-35/android.jar
KOUT=${KOUT:-../kernel/out}

rm -rf build out && mkdir -p build/classes build/apk/lib/arm64-v8a build/apk/assets build/dex out

# engine binaries as native libs (the only place Android lets apps exec from)
cp "$KOUT/linux" build/apk/lib/arm64-v8a/libkernel.so
cp "$KOUT/stub_exe" build/apk/lib/arm64-v8a/libumlstub.so
# virtio-gpu backend (see ../gpu/build-android.sh)
../gpu/build-android.sh >/dev/null
cp ../gpu/out/libsodioidgpu.so build/apk/lib/arm64-v8a/
# Mesa Zink + EGL (desktop GL for the GPU translator), from ../gpu/build-mesa.sh
if [ -d ../gpu/out/mesa/lib ]; then
  STRIP=$(ls -d "${ANDROID_HOME:-/opt/android-sdk}"/ndk/* | sort -V | tail -1)/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip
  cp -L ../gpu/out/mesa/lib/libEGL_sodioid.so build/apk/lib/arm64-v8a/libEGL_sodioid.so
  for g in ../gpu/out/mesa/lib/libgallium-*.so; do cp -L "$g" build/apk/lib/arm64-v8a/; done
  "$STRIP" build/apk/lib/arm64-v8a/libEGL_sodioid.so build/apk/lib/arm64-v8a/libgallium-*.so
fi

# guest test system: a one-file initramfs with a static self-test init
mkdir -p build/guest
aarch64-linux-gnu-gcc -static -O2 -pthread -o build/guest/init guestinit.c
# 32-bit substitution test: a bare ARM ELF32 header and its 64-bit twin
python3 -c "import struct,sys; e=bytearray(116); e[0:7]=bytes([0x7f,69,76,70,1,1,1]); struct.pack_into('<HHI',e,16,2,40,1); sys.stdout.buffer.write(e)" > build/guest/a32test32
cp build/guest/init build/guest/a32test64
chmod 755 build/guest/a32test32 build/guest/a32test64
(cd build/guest && printf 'init\na32test32\na32test64\n' | cpio -o -H newc 2>/dev/null) > build/apk/assets/guest.cpio
# empty ext4 for the data disk's metadata partition (see assets-src/README)
cp assets-src/metadata.ext4.gz build/apk/assets/

$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip --debug-mode --java build/gen
javac -nowarn --release 11 -cp "$JAR" -d build/classes $(find src build/gen -name '*.java')
$BT/d8 --min-api 29 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')

cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
(cd build/apk && zip -q -0 -r ../unsigned.apk lib assets)
$BT/zipalign -f -P 16 4 build/unsigned.apk build/aligned.apk
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
    --out out/sodioid.apk build/aligned.apk
$BT/apksigner verify out/sodioid.apk
echo "built: $(pwd)/out/sodioid.apk"
