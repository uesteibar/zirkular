#!/usr/bin/env bash
# check-app.sh <Zirkular.app> <version>: fails unless Gatekeeper on another Mac would open it, offline
# too, and it is that version. macOS only.
set -euo pipefail

app="$1"
version="$2"
plist="$app/Contents/Info.plist"

fail() {
    echo "::error::$app: $1" >&2
    exit 1
}

plist_value() {
    /usr/libexec/PlistBuddy -c "Print :$1" "$plist"
}

codesign --verify --deep --strict --verbose=2 "$app" || fail "the signature does not verify"

signature="$(codesign -dvv "$app" 2>&1)"
grep -q '^Authority=Developer ID Application:' <<<"$signature" || fail "not signed with a Developer ID Application certificate"

xcrun stapler validate "$app" || fail "no notarization ticket is stapled"

assessment="$(spctl -a -vv -t exec "$app" 2>&1)" || fail "Gatekeeper refuses it: $assessment"
grep -q ': accepted$' <<<"$assessment" || fail "Gatekeeper does not accept it: $assessment"
grep -q '^source=Notarized Developer ID$' <<<"$assessment" || fail "Gatekeeper does not see it as notarized: $assessment"

built="$(plist_value CFBundleShortVersionString)"
[ "$built" = "$version" ] || fail "Info.plist says version $built, the tag says $version"

arch="$(lipo -archs "$app/Contents/MacOS/$(plist_value CFBundleExecutable)")"
[ "$arch" = arm64 ] || fail "built for $arch, the assets are named arm64"
