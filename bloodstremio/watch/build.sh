#!/bin/sh
# Builds ../build/bloodstremio-watch.prg for one watch model: ./build.sh fenix7
# Needs Garmin's Connect IQ SDK and that model's files (both from its SDK Manager) and a developer key.
# Copy the .prg to GARMIN/Apps on the watch over USB, or run it in the simulator: monkeydo FILE MODEL
# (there, turn off Settings, Use Device HTTPS Requirements: it knows no exception for 127.0.0.1).
set -eu
cd "$(dirname "$0")"
model=${1:?name the watch model, as in ~/.Garmin/ConnectIQ/Devices}
sdk=${CONNECTIQ_SDK:-$(cat "$HOME/.Garmin/ConnectIQ/current-sdk.cfg")}
key=${GARMIN_KEY:-$HOME/.config/bloodstremio/garmin_developer_key.der}
work=../build/watch
rm -rf "$work" && mkdir -p "$work"
cp -r monkey.jungle source resources "$work/"
sed "s/\"DEVICE\"/\"$model\"/" manifest.xml >"$work/manifest.xml"
"$sdk/bin/monkeyc" -d "$model" -f "$work/monkey.jungle" -y "$key" -o ../build/bloodstremio-watch.prg -w -l 2
echo build/bloodstremio-watch.prg
