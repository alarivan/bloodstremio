# Sourced by release.sh and prerelease.sh after changing to bloodstremio/.
repo=alarivan/bloodstremio
keys=$HOME/.config/bloodstremio
gradle=app/build.gradle.kts
phone=phone/build.gradle.kts
phone_apk=bloodstremio-phone.apk
tv_apk=bloodstremio.apk

fail() {
    echo "$*" >&2
    exit 1
}

# The sed script that puts versionCode $1 and versionName $2 into both gradle files.
version_edits() {
    printf 's/versionCode = .*/versionCode = %s/; s/versionName = .*/versionName = "%s"/\n' "$1" "$2"
}

signing_tools() {
    [ -f "$keys/release.jks" ] || fail "no release key: an app signed otherwise cannot update"
    tools=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/* | sort -V | tail -1)
}

# Waits for GitHub's build of $commit, tagged $tag, and leaves both APKs signed in $out.
build_and_sign() {
    echo "GitHub is building $tag..."
    run=
    while [ -z "$run" ]; do
        sleep 5
        run=$(gh run list -R "$repo" -w build.yml -c "$commit" -e push -L 1 --json databaseId -q '.[0].databaseId')
    done
    gh run watch "$run" -R "$repo" --exit-status >/dev/null ||
        fail "the build did not pass: 'gh run rerun $run -R $repo --failed', then run this again"

    rm -rf "$out"
    gh run download "$run" -R "$repo" -n apks -D "$out/built"
    for apk in "$phone_apk" "$tv_apk"; do
        # Only what this repository's workflow built from exactly this commit gets signed.
        gh attestation verify "$out/built/$apk" -R "$repo" --signer-workflow "$repo/.github/workflows/build.yml" \
            --source-digest "$commit" >/dev/null
        "$tools/apksigner" -J-enable-native-access=ALL-UNNAMED sign --ks "$keys/release.jks" --ks-key-alias bloodstremio \
            --ks-pass "file:$keys/release.password" --out "$out/$apk" "$out/built/$apk"
    done
}

# $1 is --latest or --latest=false; further arguments go to `gh release create`.
# A draft_state of "draft" carries on with the draft an earlier run left.
publish_apks() {
    latest_flag=$1
    shift
    if [ "${draft_state:-}" = draft ]; then
        gh release upload "$tag" "$out/$phone_apk" -R "$repo" --clobber
    else
        gh release create "$tag" "$out/$phone_apk" -R "$repo" --verify-tag --draft --title "Version ${tag#v}" --notes "$notes" "$@"
    fi
    # TV apps up to version 4 take the last .apk listed: the TV's goes up last, and only then is it public.
    gh release upload "$tag" "$out/$tv_apk" -R "$repo" --clobber
    # A draft carried on from an earlier run takes this run's notes.
    gh release edit "$tag" -R "$repo" --draft=false "$latest_flag" --notes "$notes"
}
