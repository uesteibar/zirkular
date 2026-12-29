#!/usr/bin/env bash
# Isolated test for deploy/publish.sh: a copy of it and of what it runs in a temp git repository, a fake
# `gh` that keeps each release as a folder of assets, and a fake `docker`. Nothing leaves the machine.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT
export ZK_T="$tmp" PATH="$tmp/stubs:$PATH"
export GITHUB_REPOSITORY=Acme/zirkular ZK_CI_WAIT=0 ZK_CI_APPEAR_WAIT=0 ZK_CI_POLL=0
export GIT_AUTHOR_NAME=a GIT_AUTHOR_EMAIL=a@acme.test GIT_COMMITTER_NAME=a GIT_COMMITTER_EMAIL=a@acme.test
repo="$tmp/repo" builds="$tmp/releases/server-builds"
base=https://github.com/Acme/zirkular/releases/download

fail() {
  echo "FAIL: $*" >&2
  [ ! -f "$tmp/out" ] || cat "$tmp/out" >&2
  [ ! -f "$tmp/log" ] || { echo "--- log" >&2; tail -n 30 "$tmp/log" >&2; }
  exit 1
}

mkdir -p "$tmp/stubs" "$repo/deploy" "$repo/tools" "$repo/android"
cp "$root/deploy/publish.sh" "$root/deploy/ci-gate.sh" "$repo/deploy/"
cp "$root/tools/changelog.sh" "$repo/tools/"
# The copy's changelogs: an entry for every version these tests release.
entries() { # entries <word> <version>...
  jq -n --arg word "$1" '{releases: $ARGS.positional | map({version: ., date: "2026-05-01",
    changes: [{title: "\($word) in \(.)", text: "It does more."}], fixes: true})}' --args "${@:2}"
}
entries New 1.10.0 1.2.3 1.2.2 1.1.9 >"$repo/changelog.json"
entries App 0.{15..3}.0 >"$repo/android/changelog.json"

# A release is $ZK_T/releases/<tag>/, an asset is a file in it. $ZK_T/runs/<sha> is what CI says.
cat >"$tmp/stubs/gh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
case "$1 $2" in
  "run list")
    while [ "$1" != --commit ]; do shift; done
    cat "$ZK_T/runs/$2" 2>/dev/null || true
    exit ;;
esac
[ "$1" = release ] || { echo "unexpected: gh $*" >&2; exit 1; }
verb=$2; shift 2
if [ "$verb" = list ]; then
  for dir in "$ZK_T"/releases/*/; do [ ! -d "$dir" ] || basename "$dir"; done
  exit
fi
tag=$1; shift
dir="$ZK_T/releases/$tag"
case "$verb" in
  view) [ -d "$dir" ] || { echo "release not found" >&2; exit 1; }; ls "$dir" ;;
  create)
    [ ! -d "$dir" ] || { echo "already exists" >&2; exit 1; }
    mkdir -p "$dir"
    flags=()
    while [ $# -gt 0 ]; do
      case "$1" in
        --title | --target) flags+=("$1 $2"); shift 2 ;;
        --notes) printf '%s\n' "$2" >"$ZK_T/notes-$tag"; shift 2 ;;
        --*) flags+=("$1"); shift ;;
        *) cp "$1" "$dir/"; shift ;;
      esac
    done
    echo "create $tag ${flags[*]}" >>"$ZK_T/log" ;;
  upload)
    for file in "$@"; do
      [ "$file" != --clobber ] || continue
      [ ! -e "$ZK_T/fail-upload" ] || [[ $file != *.gz ]] || { echo "upload failed" >&2; exit 1; }
      cp "$file" "$dir/"
      echo "upload $tag ${file##*/}" >>"$ZK_T/log"
    done ;;
  download)
    while [ $# -gt 0 ]; do
      case "$1" in -p) name=$2; shift 2 ;; -O) out=$2; shift 2 ;; *) shift ;; esac
    done
    cp "$dir/$name" "$out" ;;
  delete-asset) rm "$dir/$1"; echo "delete $tag $1" >>"$ZK_T/log" ;;
  *) echo "unexpected: gh release $verb" >&2; exit 1 ;;
esac
EOF
# A build's digest is made of its first tag, so a test can tell which image a tag points at.
cat >"$tmp/stubs/docker" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
echo "docker $*" >>"$ZK_T/log"
case "$1 $2" in
  "buildx build")
    tag="" meta=""
    while [ $# -gt 0 ]; do
      case "$1" in
        --tag) [ -n "$tag" ] || tag=$2; shift 2 ;;
        --metadata-file) meta=$2; shift 2 ;;
        *) shift ;;
      esac
    done
    printf '{"containerimage.digest": "sha256:%s"}\n' "$(printf %s "$tag" | sha256sum | cut -c1-64)" >"$meta" ;;
  "buildx imagetools") ;;
  *) echo "unexpected: docker $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$tmp"/stubs/*

digest() { printf 'sha256:%s' "$(printf %s "ghcr.io/acme/zirkular:$1" | sha256sum | cut -c1-64)"; }
commit_of() { printf '%08x%032x' "$1" "$1"; } # the commit of build <number>
publish() { # publish <args...>: output in $tmp/out, sets $status
  status=0
  (cd "$repo" && deploy/publish.sh "$@") >"$tmp/out" 2>&1 || status=$?
}
dist() { # dist <text>: the two binaries CI built
  mkdir -p "$tmp/dist/amd64" "$tmp/dist/arm64"
  echo "x86 binary of $1" >"$tmp/dist/amd64/zirkular"
  echo "arm binary of $1" >"$tmp/dist/arm64/zirkular"
}
main_build() { # main_build <number>
  dist "build $1"
  SHA=$(commit_of "$1") NUMBER=$1 BUILT_AT=2026-05-01T10:00:00Z publish main "$tmp/dist"
}
release() { # release <version>
  dist "release $1"
  VERSION=$1 SHA=$(commit_of 7) NUMBER=7 BUILT_AT=2026-05-01T10:00:00Z publish release "$tmp/dist"
}
reset() { rm -rf "${tmp:?}/releases" "${tmp:?}/log"; mkdir -p "$tmp/releases"; : >"$tmp/log"; }
field() { jq -r "$2" "$1"; }
line_of() { grep -n -m1 -- "$1" "$tmp/log" | cut -d: -f1; }

# ---- the first build of main ------------------------------------------------------------------
reset
main_build 12
[ "$status" = 0 ] || fail "publishing build 12"
sha=$(commit_of 12) short=$(commit_of 12 | cut -c1-8)
grep -q "^create server-builds .*--prerelease" "$tmp/log" || fail "server-builds is a prerelease"
grep -q "^create server-builds .*--latest=false" "$tmp/log" || fail "server-builds is never Latest"
[ "$(line_of 'upload server-builds zirkular-main-12-.*x86_64.gz')" -lt "$(line_of "upload server-builds $sha.json")" ] \
  && [ "$(line_of 'upload server-builds zirkular-main-12-.*aarch64.gz')" -lt "$(line_of "upload server-builds $sha.json")" ] \
  && [ "$(line_of "upload server-builds $sha.json")" -lt "$(line_of 'upload server-builds main.json')" ] \
  || fail "binaries first, the channel file last"
cmp -s "$builds/main.json" "$builds/$sha.json" || fail "main.json is the commit's file"
json="$builds/main.json"
[ "$(field "$json" '[.channel, .version, .build, .sha, .commit, .built_at] | join(" ")')" \
  = "main main-$short 12 $short $sha 2026-05-01T10:00:00Z" ] || fail "main.json: $(cat "$json")"
[ "$(field "$json" .image)" = "ghcr.io/acme/zirkular@$(digest "main-$short")" ] || fail "the image, by digest"
[ "$(field "$json" 'has("notes") or has("releases")')" = false ] || fail "a main build has no notes and lists nothing"
for platform in x86_64:amd64 aarch64:arm64; do
  name="zirkular-main-12-$sha-linux-${platform%:*}.gz" key=".binaries[\"linux-${platform%:*}\"]"
  [ "$(field "$json" "$key.url")" = "$base/server-builds/$name" ] || fail "url of ${platform%:*}"
  [ "$(field "$json" "$key.sha256")" = "$(sha256sum "$builds/$name" | cut -d' ' -f1)" ] || fail "sha256 of the file at url"
  [ "$(field "$json" "$key.size")" = "$(stat -c %s "$builds/$name")" ] || fail "size of the file at url"
  [ "$(field "$json" "$key.unpacked_sha256")" = "$(sha256sum "$tmp/dist/${platform#*:}/zirkular" | cut -d' ' -f1)" ] \
    || fail "sha256 of the binary inside"
  gunzip -c "$builds/$name" | cmp -s - "$tmp/dist/${platform#*:}/zirkular" || fail "the gzip holds the binary"
done
grep -q "docker buildx build .*--platform linux/amd64,linux/arm64 .*--build-context binary=$tmp/dist " "$tmp/log" \
  || fail "one image of both, made of the published binaries"
grep -qF "docker buildx imagetools create --tag ghcr.io/acme/zirkular:main ghcr.io/acme/zirkular@$(digest "main-$short")" \
  "$tmp/log" || fail "the image tag main"

# ---- a run that finishes late never takes the channel back ------------------------------------
: >"$tmp/log"
main_build 11
[ "$status" = 0 ] || fail "publishing the older build 11"
[ -f "$builds/$(commit_of 11).json" ] || fail "the older commit is published"
[ "$(field "$builds/main.json" .build)" = 12 ] || fail "main.json went back"
! grep -q "imagetools create .*$(digest "main-$(commit_of 11 | cut -c1-8)")" "$tmp/log" || fail "image main went back"

# ---- a second run of the same commit replaces nothing -----------------------------------------
: >"$tmp/log"
main_build 12
[ "$status" = 0 ] || fail "publishing 12 again"
! grep -q "buildx build\|\.gz\|upload server-builds $(commit_of 12).json" "$tmp/log" || fail "12 was published twice"

# ---- a failed upload moves no channel, and the next run completes it --------------------------
touch "$tmp/fail-upload"
main_build 13
[ "$status" != 0 ] || fail "a failed upload passes"
[ "$(field "$builds/main.json" .build)" = 12 ] || fail "the channel moved to a build with no binaries"
rm "$tmp/fail-upload"
main_build 13
[ "$status" = 0 ] && [ "$(field "$builds/main.json" .build)" = 13 ] || fail "13 on the second try"

# ---- the newest 20 main builds are kept -------------------------------------------------------
reset
for n in $(seq 101 121); do main_build "$n"; done
[ "$status" = 0 ] || fail "publishing 21 builds"
[ "$(find "$builds" -name 'zirkular-main-*' | wc -l)" = 40 ] || fail "20 builds, two binaries each"
[ ! -e "$builds/$(commit_of 101).json" ] || fail "the file of the oldest went"
[ -e "$builds/$(commit_of 102).json" ] && [ -e "$builds/main.json" ] || fail "the rest stays"
main_build 100
[ "$status" = 0 ] && [ -e "$builds/$(commit_of 100).json" ] \
  || fail "a late build is kept by the run that published it"
[ "$(field "$builds/main.json" .build)" = 121 ] || fail "and main.json names the newest"
main_build 122
[ ! -e "$builds/$(commit_of 100).json" ] || fail "the next run prunes it"

# ---- nothing is published without both binaries -----------------------------------------------
reset
dist one
rm "$tmp/dist/arm64/zirkular"
SHA=$(commit_of 1) NUMBER=1 BUILT_AT=2026-05-01T10:00:00Z publish main "$tmp/dist"
[ "$status" != 0 ] || fail "published without the arm64 binary"
[ ! -s "$tmp/log" ] || fail "and something went out"

# ---- a release --------------------------------------------------------------------------------
reset
release 1.2.3
[ "$status" = 0 ] || fail "releasing 1.2.3"
dir="$tmp/releases/server-v1.2.3"
create=$(grep '^create server-v1.2.3 ' "$tmp/log") || fail "its GitHub Release"
for flag in --latest=false --verify-tag "--title Zirkular server 1.2.3"; do
  [[ $create == *"$flag"* ]] || fail "release flags lack $flag: $create"
done
! grep '^create ' "$tmp/log" | grep -v -- --latest=false || fail "a release that could become Latest"
(cd "$dir" && sha256sum -c SHA256SUMS >/dev/null) || fail "SHA256SUMS of both binaries"
[ "$(wc -l <"$dir/SHA256SUMS")" = 2 ] || fail "SHA256SUMS names both"
json="$builds/release.json"
[ "$(field "$json" '[.channel, .version, .build] | join(" ")')" = "release 1.2.3 7" ] || fail "release.json: $(cat "$json")"
[ "$(field "$json" .notes)" = https://github.com/Acme/zirkular/releases/tag/server-v1.2.3 ] || fail "notes"
[ "$(field "$json" '[.releases[].version] | join(" ")')" = "1.2.3 1.2.2 1.1.9" ] \
  || fail "release.json lists this release and those before it"
[ "$(field "$json" '.releases[0].changes[0].title')" = "New in 1.2.3" ] || fail "with what they bring"
[ "$(cat "$tmp/notes-server-v1.2.3")" = "- **New in 1.2.3**: It does more.

And a bunch of bug fixes.

Docker image \`ghcr.io/acme/zirkular@$(digest 1.2.3)\`. The binaries are static Linux builds. See docs/deploy.md." ] \
  || fail "the release notes: $(cat "$tmp/notes-server-v1.2.3")"
[ "$(field "$json" '.binaries["linux-aarch64"].url')" = "$base/server-v1.2.3/zirkular-1.2.3-linux-aarch64.gz" ] \
  || fail "the release's own binaries"
tags() { grep 'docker buildx build' "$tmp/log" | grep -o 'ghcr.io/acme/zirkular:[^ ]*' | sed 's/.*://' | tr '\n' ' '; }
[ "$(tags)" = "1.2.3 1.2 latest " ] || fail "image tags of the newest release: $(tags)"
[ ! -e "$builds/main.json" ] || fail "a release is not a main build"

# An older version tagged later moves neither latest nor release.json.
: >"$tmp/log"
release 1.1.9
[ "$status" = 0 ] && [ "$(tags)" = "1.1.9 1.1 " ] || fail "tags of an older minor: $(tags)"
[ "$(field "$builds/release.json" .version)" = 1.2.3 ] || fail "release.json went back"
: >"$tmp/log"
release 1.2.2
[ "$status" = 0 ] && [ "$(tags)" = "1.2.2 " ] || fail "tags of an older patch: $(tags)"
# Versions are numbers: 1.10.0 is after 1.2.3.
: >"$tmp/log"
release 1.10.0
[ "$(tags)" = "1.10.0 1.10 latest " ] && [ "$(field "$builds/release.json" .version)" = 1.10.0 ] \
  || fail "1.10.0 is the newest: $(tags)"
# A second run of a release goes through.
release 1.10.0
[ "$status" = 0 ] || fail "releasing again"
# A version the changelog says nothing of goes nowhere.
: >"$tmp/log"
release 1.11.0
[ "$status" != 0 ] && grep -q "changelog.json has no entry for 1.11.0" "$tmp/out" || fail "a release with no entry"
[ ! -s "$tmp/log" ] || fail "and something went out"

# ---- the Android app --------------------------------------------------------------------------
android() { # android <version>
  echo "apk of $1" >"$tmp/app.apk"
  VERSION=$1 SHA=$(commit_of 7) publish android "$tmp/app.apk"
}
reset
main_build 12
release 1.2.3
cp -r "$builds" "$tmp/before"
: >"$tmp/log"
android 0.14.0
[ "$status" = 0 ] || fail "releasing the app 0.14.0"
dir="$tmp/releases/android-v0.14.0" json="$builds/android.json"
create=$(grep '^create android-v0.14.0 ' "$tmp/log") || fail "its GitHub Release"
for flag in --latest=false --verify-tag "--title Zirkular for Android 0.14.0"; do
  [[ $create == *"$flag"* ]] || fail "release flags lack $flag: $create"
done
[ "$(cat "$tmp/notes-android-v0.14.0")" = "- **App in 0.14.0**: It does more.

And a bunch of bug fixes.

Signed APK of Zirkular for Android 0.14.0." ] || fail "its notes: $(cat "$tmp/notes-android-v0.14.0")"
[ "$(cat "$dir/zirkular-0.14.0.apk")" = "apk of 0.14.0" ] || fail "its APK"
[ "$(field "$json" 'keys_unsorted | join(" ")')" = "version url sha256 size releases" ] || fail "android.json: $(cat "$json")"
[ "$(field "$json" '"\(.version) \(.url)"')" = "0.14.0 $base/android-v0.14.0/zirkular-0.14.0.apk" ] || fail "where the APK is"
[ "$(field "$json" .sha256)" = "$(sha256sum "$dir/zirkular-0.14.0.apk" | cut -d' ' -f1)" ] || fail "sha256 of the APK"
[ "$(field "$json" .size)" = "$(stat -c %s "$dir/zirkular-0.14.0.apk")" ] || fail "size of the APK"
[ "$(field "$json" '[.releases[].version] | join(" ")')" = "$(echo 0.{14..5}.0)" ] || fail "the newest ten, from this one on"
[ "$(field "$json" '.releases[0].changes[0].title')" = "App in 0.14.0" ] || fail "with what the app's releases bring"
[ "$(grep -c ' server-builds ' "$tmp/log")" = 1 ] || fail "it touches one file of the server's builds"
rm "$json"
diff -r "$tmp/before" "$builds" >/dev/null || fail "and leaves the server's as they were"

# An older version tagged later is released, and the app is not told of it.
android 0.15.0
android 0.14.0
android 0.9.0
[ "$status" = 0 ] && [ -e "$tmp/releases/android-v0.9.0/zirkular-0.9.0.apk" ] || fail "releasing the older 0.9.0"
[ "$(field "$json" .version)" = 0.15.0 ] || fail "android.json went back"
# A second run of a release goes through, and says what is there now.
rm "$json"
android 0.15.0
[ "$status" = 0 ] && [ "$(field "$json" .version)" = 0.15.0 ] || fail "releasing the app again"

# The server's builds are pruned around it.
for n in $(seq 201 221); do main_build "$n"; done
[ "$status" = 0 ] && [ -e "$json" ] && [ ! -e "$builds/$(commit_of 12).json" ] || fail "pruning takes android.json"

# A version without an entry, or an APK that is not there, publishes nothing.
: >"$tmp/log"
android 0.16.0
[ "$status" != 0 ] && grep -q "android/changelog.json has no entry for 0.16.0" "$tmp/out" || fail "an app with no entry"
VERSION=0.15.0 SHA=$(commit_of 7) publish android "$tmp/nowhere.apk"
[ "$status" != 0 ] && grep -q "no APK at" "$tmp/out" || fail "no APK"
[ ! -s "$tmp/log" ] || fail "and something went out"

# ---- which tag may release --------------------------------------------------------------------
git init -q -b main "$repo"
commit() { # commit <path>: a commit that changes it; prints the commit
  mkdir -p "$repo/$(dirname "$1")"
  echo "$RANDOM$RANDOM" >>"$repo/$1"
  git -C "$repo" add -A
  git -C "$repo" commit -qm "$1"
  git -C "$repo" rev-parse HEAD
}
ci_says() { mkdir -p "$tmp/runs"; echo "completed $2 https://ci/$1" >"$tmp/runs/$1"; }
green=$(commit src/a)
android=$(commit android/a)
red=$(commit src/b)
untested=$(commit src/c)
git -C "$repo" update-ref refs/remotes/origin/main HEAD
git -C "$repo" checkout -q -b side
off=$(commit src/d)
ci_says "$green" success
ci_says "$red" failure
ci_says "$off" success

publish check-tag server-v1.2.3 "$green"
[ "$status" = 0 ] && grep -qx version=1.2.3 "$tmp/out" || fail "a tag on a green commit of main"
publish check-tag server-v1.2.3 "$android"
[ "$status" = 0 ] || fail "an Android-only commit gets no run: the commit before it decides"
publish check-tag server-v1.2.4 "$green"
[ "$status" != 0 ] && grep -q "changelog.json has no entry for 1.2.4" "$tmp/out" || fail "a tag with no entry"
! grep -q "^version=" "$tmp/out" || fail "and it names a version to build"
for tag in server-1.2.3 server-v1.2 server-v1.2.3-rc1 server-v01.2.3 v1.2.3; do
  publish check-tag "$tag" "$green"
  [ "$status" != 0 ] && grep -q "must look like server-v1.2.3" "$tmp/out" || fail "$tag is refused with a message"
done
publish check-tag server-v1.2.3 "$off"
[ "$status" != 0 ] && grep -q "is not on main" "$tmp/out" || fail "a commit off main"
publish check-tag server-v1.2.3 "$red"
[ "$status" != 0 ] && grep -q "CI verify did not pass" "$tmp/out" || fail "a red commit"
publish check-tag server-v1.2.3 "$untested"
[ "$status" != 0 ] && grep -q "no CI verify run" "$tmp/out" || fail "a commit CI never ran"

echo "publish tests: ok"
