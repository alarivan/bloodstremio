#!/bin/sh
# Writes ../source/Gesture.mc, the detector as the watch runs it, from bump.blood and exports.blood.
# `./generate.sh --check` fails unless the checked-in file is what they give. The watch app's own build
# does not need this: only a change of the detector does.
#
# BLOOD is a Blood compiler with `--emit monkeyc` and BLOOD_STD_STORE its std store, both built from the
# compiler's commit 5f3d18ad44 (branch bloodstremio/5-monkey-c, not published yet):
#   blood build --dev blood.drive.main -o blood-mc && ./blood-mc build --std-store std-store
set -eu
here=$(cd "$(dirname "$0")" && pwd)
: "${BLOOD:?set BLOOD to the compiler with --emit monkeyc}" "${BLOOD_STD_STORE:?set it to that compiler\'s std store}"
BLOOD=$(realpath "$BLOOD")
BLOOD_STD_STORE=$(realpath "$BLOOD_STD_STORE")
export BLOOD_STD_STORE
kept=$here/../source/Gesture.mc
new=$(mktemp -d)
trap 'rm -rf "$new"' EXIT
(cd "$here/../.." && "$BLOOD" build bloodstremio.watch.app --emit monkeyc -o "$new/Gesture.mc")
if [ "${1:-}" = --check ]; then
    cmp "$new/Gesture.mc" "$kept" && echo "watch/source/Gesture.mc is up to date"
else
    cp "$new/Gesture.mc" "$kept"
fi
