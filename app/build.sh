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

# guest test system: a one-file initramfs with a static self-test init
mkdir -p build/guest
aarch64-linux-gnu-gcc -static -O2 -pthread -o build/guest/init guestinit.c
(cd build/guest && echo init | cpio -o -H newc 2>/dev/null) > build/apk/assets/guest.cpio

$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip --debug-mode
javac -nowarn --release 11 -cp "$JAR" -d build/classes $(find src -name '*.java')
$BT/d8 --min-api 29 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')

cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
(cd build/apk && zip -q -0 -r ../unsigned.apk lib assets)
$BT/zipalign -f -P 16 4 build/unsigned.apk build/aligned.apk
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
    --out out/sodioid.apk build/aligned.apk
$BT/apksigner verify out/sodioid.apk
echo "built: $(pwd)/out/sodioid.apk"
