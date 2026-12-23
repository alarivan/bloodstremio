#!/bin/sh
# Builds build/bloodstremio.apk (armeabi-v7a, debug-signed; Gradle for the Java side, Blood for the rest). `./build.sh install` also runs it on $ANDROID_SERIAL.
# BLOOD is the compiler with the android-armv7 target, BLOOD_STD_STORE its std store.
set -eu
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
export ANDROID_HOME="$sdk"
# Gradle 8.14 runs on JDK 21, not on the newer default.
if [ -d "$HOME/.local/share/mise/installs/java/21" ]; then export JAVA_HOME="$HOME/.local/share/mise/installs/java/21"; fi
blood=${BLOOD:-$PWD/../compiler/.blood-out/blood1}
export BLOOD_STD_STORE="${BLOOD_STD_STORE:-$PWD/../compiler/.blood-out/std-store1}"

gen=app/build/blood
rm -rf "$gen" && mkdir -p "$gen/jniLibs/armeabi-v7a" build
"$blood" build bloodstremio.android --emit cdylib --target android-armv7 -o "$gen/jniLibs/armeabi-v7a/libbloodstremio.so"
./gradlew --quiet :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk build/bloodstremio.apk
echo build/bloodstremio.apk

if [ "${1:-}" = install ]; then
    adb=$sdk/platform-tools/adb
    : "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device}"
    "$adb" install -r build/bloodstremio.apk
    "$adb" shell am start -n app.bloodstremio.tv/.HomeActivity
fi
