#!/usr/bin/env bash
# Tests of release.sh with fake values. Run by `just desktop-test`; macOS still ships bash 3.2.
set -uo pipefail

release="$(cd "$(dirname "$0")" && pwd)/release.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

# check <name> <expected status> <expected output, stdout and stderr together> <args of release.sh...>
check() {
    local name="$1" status="$2" expected="$3" output actual
    shift 3
    output="$("$release" "$@" 2>&1)"
    actual=$?
    if [ "$actual" != "$status" ] || [ "$output" != "$expected" ]; then
        printf 'FAIL %s\n  expected (%s): %s\n  got      (%s): %s\n' "$name" "$status" "$expected" "$actual" "$output"
        failures=$((failures + 1))
    fi
}

check 'a release tag names the version and the assets' 0 'VERSION=1.20.3
DMG=Zirkular-1.20.3-arm64.dmg
ARCHIVE=Zirkular-1.20.3-arm64.app.tar.gz' plan desktop-v1.20.3

for tag in desktop-1.2.3 desktop-v1.2 desktop-v1.2.3-rc1 desktop-v01.2.3 android-v1.2.3 main; do
    check "$tag is refused" 1 "::error::The tag must look like desktop-v1.2.3, got $tag" plan "$tag"
done

export ONE=set TWO='' THREE=set
unset FOUR
check 'present secrets pass' 0 '' require ONE THREE
check 'every missing secret is named' 1 '::error::Missing secret: TWO
::error::Missing secret: FOUR' require ONE TWO THREE FOUR

export GITHUB_REPOSITORY=someone/something
printf 'c2lnbmF0dXJl\n' >"$work/archive.sig"
check 'latest.json offers this tag to Apple silicon' 0 '{
  "version": "1.2.3",
  "platforms": {
    "darwin-aarch64": {
      "signature": "c2lnbmF0dXJl",
      "url": "https://github.com/someone/something/releases/download/desktop-v1.2.3/Zirkular-1.2.3-arm64.app.tar.gz"
    }
  }
}' latest-json 1.2.3 "$work/archive.sig"

: >"$work/empty.sig"
check 'an empty signature is refused' 1 "::error::No signature in $work/empty.sig" latest-json 1.2.3 "$work/empty.sig"

"$release" latest-json 1.2.3 "$work/archive.sig" >"$work/latest.json"
check 'latest.json of this tag passes' 0 '' check-latest 1.2.3 "$work/latest.json"
check 'latest.json of another tag is refused' 1 "::error::$work/latest.json does not offer version 1.2.4 and its asset" \
    check-latest 1.2.4 "$work/latest.json"

if [ "$failures" -gt 0 ]; then
    echo "release.sh: $failures failed"
    exit 1
fi
echo 'release.sh: all passed'
