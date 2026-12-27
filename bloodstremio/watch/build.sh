#!/bin/sh
# Builds ../build/bloodstremio-watch.prg for one watch model: ./build.sh fenix7
# `./build.sh fenix7 recorder` builds the motion recorder instead: ../build/recorder.prg
# BLOOD is a compiler with `--emit monkeyc`, BLOOD_STD_STORE its std store; the recorder needs neither.
# Needs Garmin's Connect IQ SDK and that model's files (both from its SDK Manager) and a developer key.
# Copy the .prg to GARMIN/Apps on the watch over USB, or run it in the simulator: monkeydo FILE MODEL
# (there, turn off Settings, Use Device HTTPS Requirements: it knows no exception for 127.0.0.1).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
model=${1:?name the watch model, as in ~/.Garmin/ConnectIQ/Devices}
sdk=${CONNECTIQ_SDK:-$(cat "$HOME/.Garmin/ConnectIQ/current-sdk.cfg")}
key=${GARMIN_KEY:-$HOME/.config/bloodstremio/garmin_developer_key.der}
work=$here/../build/watch
app=${2:-.}
out=bloodstremio-watch.prg
[ "$app" = . ] || out=$app.prg
rm -rf "$work" && mkdir -p "$work"
cp -r "$here/." "$work/"
if [ "$app" = . ]; then
    (cd "$here/.." && BLOOD_STD_STORE="${BLOOD_STD_STORE:-$here/../../compiler/.blood-out/std-store1}" \
        "${BLOOD:-$here/../../compiler/.blood-out/blood1}" build bloodstremio.watch.app --emit monkeyc -o "$here/../build/watch/source/Gesture.mc")
fi
sed "s/\"DEVICE\"/\"$model\"/" "$here/$app/manifest.xml" >"$work/$app/manifest.xml"
"$sdk/bin/monkeyc" -d "$model" -f "$work/$app/monkey.jungle" -y "$key" -o "$here/../build/$out" -w -l 2
echo "build/$out"
