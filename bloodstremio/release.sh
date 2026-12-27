#!/bin/sh
# Publishes the next version as a GitHub release, which the app's Update row and `bloodstremio update`
# install: GitHub Actions builds the tagged commit (.github/workflows/build.yml), and this signs it
# with the release key, which never leaves this computer. `./release.sh "what changed"`
# Run it again after a failure and it carries on with the same version.
set -eu
cd "$(dirname "$0")"
notes=${1:?usage: ./release.sh \"what changed\"}
. ./release-common.sh
signing_tools
[ -z "$(git status --porcelain)" ] || fail "commit your changes first"
n=$(sed -n 's/^ *versionCode = \([0-9]*\)/\1/p' $gradle)
if ! git tag --points-at HEAD | grep -qx "v$n" || gh release view "v$n" -R $repo >/dev/null 2>&1; then
    n=$((n + 1))
    sed -i "$(version_edits "$n" "$n")" "$gradle" "$phone"
    git commit -qm "Version $n" $gradle $phone
    git tag "v$n"
fi
tag=v$n
git push -q origin HEAD "$tag"
commit=$(git rev-parse HEAD)
out=build/release
build_and_sign
publish_apks --latest
