#!/usr/bin/env bash
# Builds the Sodioid probe APK with the plain SDK/NDK tools (no Gradle).
# Usage: ANDROID_HOME=/opt/android-sdk ./build.sh   -> out/sodioid-probe.apk
set -euo pipefail
cd "$(dirname "$0")"

SDK=${ANDROID_HOME:-/opt/android-sdk}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-35/android.jar
NDK=$(ls -d "$SDK"/ndk/* | sort -V | tail -1)
CC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang

rm -rf build out && mkdir -p build/classes build/apk/lib/arm64-v8a build/dex out

# native
CFLAGS="-O2 -Wall -Wextra -Wno-unused-parameter -Wno-missing-field-initializers -fPIC"
LDPAGE="-Wl,-z,max-page-size=16384"
$CC $CFLAGS -shared $LDPAGE -o build/apk/lib/arm64-v8a/libprobe.so jni/probe.c -lvulkan -llog
$CC -O2 -fPIE -pie $LDPAGE -o build/apk/lib/arm64-v8a/libexechelper.so jni/exechelper.c

# resources + manifest
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip --debug-mode

# java -> dex
javac -nowarn --release 11 -cp "$JAR" -d build/classes $(find src -name '*.java')
$BT/d8 --min-api 29 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')

# assemble
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
(cd build/apk && zip -q -0 -r ../unsigned.apk lib)
$BT/zipalign -f -P 16 4 build/unsigned.apk build/aligned.apk

[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias sodioid -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Sodioid Debug" >/dev/null
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
    --out out/sodioid-probe.apk build/aligned.apk
$BT/apksigner verify out/sodioid-probe.apk
echo "built: $(pwd)/out/sodioid-probe.apk"
