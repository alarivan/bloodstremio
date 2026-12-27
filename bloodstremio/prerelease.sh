#!/bin/sh
# Bot only. Rerun with the same source commit after a failure. A dry run prepares
# the version commit but leaves no tag; GitHub cannot build until the tag is pushed.
set -eu
cd "$(dirname "$0")"
. ./release-common.sh

dry_run=false
if [ "${1:-}" = --dry-run ]; then dry_run=true; shift; fi
[ "$#" -eq 2 ] && [ -n "$2" ] || fail 'usage: ./prerelease.sh [--dry-run] BRANCH_OR_COMMIT "what to try"'
source=$(git rev-parse --verify --end-of-options "$1^{commit}")
notes=$2
git merge-base --is-ancestor refs/heads/main "$source" || fail "$source does not contain main"
# The local main may be behind. A commit of GitHub's that is unknown here is not in the source either.
remote_main=$(git ls-remote origin refs/heads/main | cut -f1)
[ -n "$remote_main" ] && git merge-base --is-ancestor "$remote_main" "$source" 2>/dev/null ||
    fail "$source does not contain GitHub's main"

if ! $dry_run; then
    # Two runs at once would take the same number.
    exec 9>"$(git rev-parse --git-common-dir)/prerelease.lock"
    flock -n 9 || fail "another pre-release is running"
fi
latest_release() {
    gh api "repos/$repo/releases/latest" --jq .tag_name
}
latest=$(latest_release)
printf '%s\n' "$latest" | grep -Eq '^v[1-9][0-9]*$' || fail "unexpected stable release tag: $latest"
code=${latest#v}
next=$((code + 1))
prefix=refs/tags/v$next-beta

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
trap 'exit 1' HUP INT TERM
remote=$(git ls-remote --refs --tags origin "$prefix*")
local_tags=$(git for-each-ref --format='%(objectname) %(refname)' "$prefix*")
tags=$(printf '%s\n%s\n' "$remote" "$local_tags" | awk -v prefix="$prefix" '
    $2 ~ ("^" prefix "[1-9][0-9]*$") {
        if ($2 in seen && seen[$2] != $1) {
            print "local and remote " $2 " disagree" > "/dev/stderr"
            exit 1
        }
        if (!($2 in seen)) print $1, $2
        seen[$2] = $1
    }')
printf '%s\n' "$tags" | sort -k2,2Vr > "$tmp/tags"

newest=
commit=
while read -r oid ref && [ -n "$ref" ]; do
    if [ -z "$newest" ]; then newest=$ref; fi
    if ! git cat-file -e "$oid^{commit}" 2>/dev/null; then
        git fetch --no-tags --no-write-fetch-head origin "$ref"
    fi
    if [ "$(git show -s --format=%P "$oid")" = "$source" ]; then
        # Republishing an older beta after a newer one would put it first in Obtainium.
        [ "$ref" = "$newest" ] || fail "${ref##*/} has been superseded by ${newest##*/}"
        tag=${ref##*/}
        commit=$(git rev-parse "$oid^{commit}")
        break
    fi
done < "$tmp/tags"

if [ -z "$commit" ]; then
    beta=${newest#"$prefix"}
    tag=v$next-beta$(( ${beta:-0} + 1 ))
fi
# A private index stamps the reviewed tree, not the checkout or its staged changes.
tree=$(
    cd "$(git rev-parse --show-toplevel)"
    export GIT_INDEX_FILE="$tmp/index"
    git read-tree "$source"
    edits=$(version_edits "$code" "${tag#v}")
    for file in "bloodstremio/$gradle" "bloodstremio/$phone"; do
        git show "$source:$file" > "$tmp/original"
        # Another number is a full release that was started and not finished.
        grep -Eq "^[[:space:]]*versionCode = $code$" "$tmp/original" ||
            fail "$file in $source is not at versionCode $code, the last release's: finish that release first"
        sed "$edits" "$tmp/original" > "$tmp/stamped"
        grep -Eq "^[[:space:]]*versionName = \"${tag#v}\"$" "$tmp/stamped" || fail "could not stamp $file"
        blob=$(git hash-object -w "$tmp/stamped")
        git update-index --cacheinfo "100644,$blob,$file"
    done
    git write-tree
)
if [ -z "$commit" ]; then
    commit=$(git commit-tree "$tree" -p "$source" -m "Version ${tag#v}")
else
    [ "$(git rev-parse "$commit^{tree}")" = "$tree" ] || fail "$tag does not match the versioned source tree"
fi

echo "$tag: $commit (source $source; versionCode $code on TV and phone)"
if $dry_run; then
    git diff --no-ext-diff "$source" "$commit" --
    echo "Dry run: no tag, push, signing or publishing. GitHub build requires the tag push."
    exit 0
fi

# Query drafts too, and stop on API errors instead of treating them as a missing release.
draft_state=$(gh api --paginate "repos/$repo/releases?per_page=100" --jq \
    ".[] | select(.tag_name == \"$tag\") | if (.prerelease | not) then \"stable\" elif .draft then \"draft\" else \"published\" end")
case "$draft_state" in
    published) echo "$tag is already published"; exit 0 ;;
    draft|'') ;;
    *) fail "unexpected release state for $tag: $draft_state" ;;
esac
signing_tools
ref=refs/tags/$tag
if ! git show-ref --verify --quiet "$ref"; then git tag --no-sign "$tag" "$commit"; fi
git push --no-follow-tags -q origin "$ref:$ref"
out=$tmp/release
build_and_sign
[ "$(latest_release)" = "$latest" ] || fail "the stable release changed while $tag was building; not publishing it"
publish_apks --latest=false --prerelease
