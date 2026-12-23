#!/bin/sh
# Builds build/bloodstremio.apk (the TV; 32- and 64-bit ARM) and build/bloodstremio-phone.apk (the phone; arm64),
# Gradle for the Java side, Blood for the rest. `./build.sh install` also runs it on $ANDROID_SERIAL.
# BLOOD is the compiler with the android-armv7 target, BLOOD_STD_STORE its std store.
# Signed with ~/.config/bloodstremio/release.jks when it is there, else with the debug key.
set -eu
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
export ANDROID_HOME="$sdk"
# Gradle 8.14 runs on JDK 21, not on the newer default.
if [ -d "$HOME/.local/share/mise/installs/java/21" ]; then export JAVA_HOME="$HOME/.local/share/mise/installs/java/21"; fi
blood=${BLOOD:-$PWD/../compiler/.blood-out/blood1}
export BLOOD_STD_STORE="${BLOOD_STD_STORE:-$PWD/../compiler/.blood-out/std-store1}"

gen=app/build/blood
rm -rf "$gen" && mkdir -p build
for pair in android-armv7:armeabi-v7a android-arm64:arm64-v8a; do
    mkdir -p "$gen/jniLibs/${pair#*:}"
    "$blood" build bloodstremio.android --emit cdylib --target "${pair%:*}" -o "$gen/jniLibs/${pair#*:}/libbloodstremio.so"
done
# The phone app's library: arm64 only.
phone=phone/build/blood/jniLibs/arm64-v8a
rm -rf phone/build/blood && mkdir -p "$phone"
"$blood" build bloodstremio.phone.android --emit cdylib --target android-arm64 -o "$phone/libbloodstremio.so"
./gradlew --quiet :app:assembleRelease :phone:assembleRelease
cp app/build/outputs/apk/release/app-release.apk build/bloodstremio.apk
cp phone/build/outputs/apk/release/phone-release.apk build/bloodstremio-phone.apk
echo build/bloodstremio.apk build/bloodstremio-phone.apk

if [ "${1:-}" = install ]; then
    adb=$sdk/platform-tools/adb
    : "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device}"
    "$adb" install -r build/bloodstremio.apk
    "$adb" shell am start -n app.bloodstremio.tv/app.bloodstremio.HomeActivity
fi
