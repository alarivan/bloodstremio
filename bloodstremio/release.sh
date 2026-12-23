#!/bin/sh
# Builds the next version and publishes it as a GitHub release, which the app's Update row and
# `bloodstremio update` install. `./release.sh "what changed"`
set -eu
cd "$(dirname "$0")"
notes=${1:?usage: ./release.sh \"what changed\"}
[ -f "$HOME/.config/bloodstremio/release.jks" ] || { echo "no release key: an app signed otherwise cannot update"; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "commit your changes first"; exit 1; }
gradle=app/build.gradle.kts
n=$(($(sed -n 's/^ *versionCode = \([0-9]*\)/\1/p' $gradle) + 1))
sed -i "s/versionCode = .*/versionCode = $n/; s/versionName = .*/versionName = \"$n\"/" $gradle
./build.sh
git commit -qm "Version $n" $gradle
git push -q
gh release create "v$n" build/bloodstremio.apk --title "Version $n" --notes "$notes"
