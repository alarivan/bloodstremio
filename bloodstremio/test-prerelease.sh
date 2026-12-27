#!/bin/sh
# Run with ./test-prerelease.sh. All refs and GitHub responses are disposable fixtures.
set -eu
scripts=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export HOME="$tmp/home" GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
mkdir -p "$HOME" "$tmp/bin" "$tmp/repo"
export PATH="$tmp/bin:$PATH" LATEST=v20
cat > "$tmp/bin/gh" <<'EOF'
#!/bin/sh
set -eu
[ "$*" = 'api repos/alarivan/bloodstremio/releases/latest --jq .tag_name' ]
printf '%s\n' "$LATEST"
EOF
chmod +x "$tmp/bin/gh"

cd "$tmp/repo"
git init -q -b main
git config user.name Tester
git config user.email test@example.invalid
mkdir -p bloodstremio/app bloodstremio/phone
for app in app phone; do
    printf '    versionCode = 20\n    versionName = "20"\n' > "bloodstremio/$app/build.gradle.kts"
done
git add bloodstremio
git commit -qm 'Version 20'
git branch stale
git commit -qm 'Advance main' --allow-empty
git switch -qc trial
git commit -qm 'Reviewed change' --allow-empty
trial=$(git rev-parse HEAD)
git clone -q --bare . "$tmp/origin"
git remote add origin "$tmp/origin"
cp "$scripts/prerelease.sh" "$scripts/release-common.sh" bloodstremio/
pre() { sh bloodstremio/prerelease.sh --dry-run "$1" 'What to try'; }

if pre stale > "$tmp/output" 2>&1; then echo 'accepted stale branch' >&2; exit 1; fi
grep -Fq 'does not contain main' "$tmp/output"

# The selected tree comes from the reviewed ref, even with staged and unstaged changes.
printf 'staged\n' >> bloodstremio/phone/build.gradle.kts
git add bloodstremio/phone/build.gradle.kts
printf 'unstaged\n' >> bloodstremio/phone/build.gradle.kts
refs=$(git show-ref)
changes=$(git diff HEAD)
status=$(git status --porcelain)
first=$(pre trial)
printf '%s\n' "$first" | grep -Eq '^v21-beta1: .*versionCode 20 on TV and phone'
commit=$(printf '%s\n' "$first" | awk 'NR == 1 { print $2 }')
[ "$(git show -s --format=%P "$commit")" = "$trial" ]
for app in app phone; do
    [ "$(git show "$commit:bloodstremio/$app/build.gradle.kts")" = '    versionCode = 20
    versionName = "21-beta1"' ]
done
[ "$(git show-ref)" = "$refs" ]
[ "$(git diff HEAD)" = "$changes" ]
[ "$(git status --porcelain)" = "$status" ]

# A local tag left by a failed push resumes the exact commit, not a fresh version.
git update-ref refs/tags/v21-beta1 "$commit"
retry=$(pre "$trial")
[ "$retry" = "$first" ]
second=$(pre main)
printf '%s\n' "$second" | grep -Eq '^v21-beta2: .*versionCode 20 on TV and phone'

# A remote-only tag reserves its number; compare numeric suffixes past beta9.
git --git-dir="$tmp/origin" update-ref refs/tags/v21-beta9 refs/heads/stale
git --git-dir="$tmp/origin" update-ref refs/tags/v21-beta10 refs/heads/stale
next=$(pre main)
printf '%s\n' "$next" | grep -Eq '^v21-beta11: .*versionCode 20 on TV and phone'
if pre trial > "$tmp/output" 2>&1; then echo 'accepted superseded beta' >&2; exit 1; fi
grep -Fq 'superseded by v21-beta10' "$tmp/output"

git --git-dir="$tmp/origin" update-ref refs/tags/v21-beta1 refs/heads/stale
if pre main > "$tmp/output" 2>&1; then echo 'accepted conflicting tag' >&2; exit 1; fi
grep -Fq 'local and remote refs/tags/v21-beta1 disagree' "$tmp/output"

# GitHub's main is ahead of the local one.
git --git-dir="$tmp/origin" update-ref refs/heads/main "$trial"
if pre main > "$tmp/output" 2>&1; then echo "accepted a commit without GitHub's main" >&2; exit 1; fi
grep -Fq "does not contain GitHub's main" "$tmp/output"
git --git-dir="$tmp/origin" update-ref refs/heads/main refs/heads/stale

# A full release that stopped after its "Version 21" commit, in either app.
git --git-dir="$tmp/origin" update-ref -d refs/tags/v21-beta1
stamp() { # app or phone, number
    printf '    versionCode = %s\n    versionName = "%s"\n' "$2" "$2" > "bloodstremio/$1/build.gradle.kts"
    git commit -qm "$1 at $2" "bloodstremio/$1/build.gradle.kts"
}
refused() {
    if pre HEAD > "$tmp/output" 2>&1; then echo "accepted an unfinished release ($1)" >&2; exit 1; fi
    grep -Fq "bloodstremio/$1/build.gradle.kts in" "$tmp/output"
    grep -Fq 'is not at versionCode 20' "$tmp/output"
}
stamp app 21
refused app
stamp app 20
stamp phone 21
refused phone
stamp app 21

LATEST=v21
rolled=$(pre HEAD)
printf '%s\n' "$rolled" | grep -Eq '^v22-beta1: .*versionCode 21 on TV and phone'
echo 'Pre-release allocation, tree isolation, and retry checks passed'
