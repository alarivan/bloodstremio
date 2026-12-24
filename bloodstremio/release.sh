#!/bin/sh
# Publishes the next version as a GitHub release, which the app's Update row and `bloodstremio update`
# install: GitHub Actions builds the tagged commit (.github/workflows/build.yml), and this signs it
# with the release key, which never leaves this computer. `./release.sh "what changed"`
# Run it again after a failure and it carries on with the same version.
set -eu
cd "$(dirname "$0")"
notes=${1:?usage: ./release.sh \"what changed\"}
repo=alarivan/bloodstremio
keys=$HOME/.config/bloodstremio
[ -f "$keys/release.jks" ] || { echo "no release key: an app signed otherwise cannot update"; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "commit your changes first"; exit 1; }
tools=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/* | sort -V | tail -1)
gradle=app/build.gradle.kts
phone=phone/build.gradle.kts
n=$(sed -n 's/^ *versionCode = \([0-9]*\)/\1/p' $gradle)
if ! git tag --points-at HEAD | grep -qx "v$n" || gh release view "v$n" -R $repo >/dev/null 2>&1; then
    n=$((n + 1))
    sed -i "s/versionCode = .*/versionCode = $n/; s/versionName = .*/versionName = \"$n\"/" $gradle $phone
    git commit -qm "Version $n" $gradle $phone
    git tag "v$n"
fi
git push -q origin HEAD "v$n"
commit=$(git rev-parse HEAD)

echo "GitHub is building v$n..."
run=
while [ -z "$run" ]; do
    sleep 5
    run=$(gh run list -R $repo -w build.yml -c "$commit" -e push -L 1 --json databaseId -q '.[0].databaseId')
done
gh run watch "$run" -R $repo --exit-status >/dev/null

out=build/release
rm -rf "$out"
gh run download "$run" -R $repo -n apks -D "$out/built"
for apk in bloodstremio-phone.apk bloodstremio.apk; do
    # Only what this repository's workflow built from exactly this commit gets signed.
    gh attestation verify "$out/built/$apk" -R $repo --signer-workflow $repo/.github/workflows/build.yml \
        --source-digest "$commit" >/dev/null
    "$tools/apksigner" -J-enable-native-access=ALL-UNNAMED sign --ks "$keys/release.jks" --ks-key-alias bloodstremio \
        --ks-pass "file:$keys/release.password" --out "$out/$apk" "$out/built/$apk"
done

# TV apps up to version 4 take the last .apk listed: the TV's goes up last, and only then is it public.
gh release create "v$n" "$out/bloodstremio-phone.apk" -R $repo --verify-tag --draft --title "Version $n" --notes "$notes"
gh release upload "v$n" "$out/bloodstremio.apk" -R $repo
gh release edit "v$n" -R $repo --draft=false --latest
