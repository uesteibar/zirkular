#!/usr/bin/env bash
# The parts of the Mac release job that need no Mac. Tests: test.sh. macOS still ships bash 3.2.
# A release wants its entry in desktop/changelog.json.
set -euo pipefail

desktop="$(cd "$(dirname "$0")/.." && pwd)"

# entry <notes|text> <version>: what that release brings, from the Mac app's changelog.
entry() {
    "$desktop/../tools/changelog.sh" "$1" "$desktop/changelog.json" "$2"
}

error() {
    echo "::error::$1" >&2
}

fail() {
    error "$1"
    exit 1
}

archive_name() {
    echo "Zirkular-$1-arm64.app.tar.gz"
}

archive_url() {
    echo "https://github.com/$GITHUB_REPOSITORY/releases/download/desktop-v$1/$(archive_name "$1")"
}

# plan <tag>: the version and the asset names, as lines for $GITHUB_ENV.
plan() {
    local tag="$1" number='(0|[1-9][0-9]*)' shape
    shape="^desktop-v($number\.$number\.$number)\$"
    [[ "$tag" =~ $shape ]] || fail "The tag must look like desktop-v1.2.3, got $tag"
    local version="${BASH_REMATCH[1]}"
    # The first step of the release job: a tag with no entry stops it here.
    entry text "$version" >/dev/null
    echo "VERSION=$version"
    echo "DMG=Zirkular-$version-arm64.dmg"
    echo "ARCHIVE=$(archive_name "$version")"
}

# require <name>...: every named environment variable is set.
require() {
    local name missing=0
    for name in "$@"; do
        if [ -z "${!name:-}" ]; then
            error "Missing secret: $name"
            missing=1
        fi
    done
    return "$missing"
}

# notes <version>: the notes of the GitHub release.
notes() {
    local entry
    entry=$(entry notes "$1")
    printf '%s\n\n%s\n' "$entry" \
        "Zirkular for Mac $1, for Apple silicon. Download the dmg; an installed app updates itself."
}

# latest-json <version> <signature file>: what the updater of an installed app reads. Its notes are
# the text of the app's update dialog.
latest_json() {
    local version="$1" signature="$2" text
    [ -s "$signature" ] || fail "No signature in $signature"
    text=$(entry text "$version")
    jq -n --arg version "$version" --arg notes "$text" --arg signature "$(cat "$signature")" \
        --arg url "$(archive_url "$version")" \
        '{version: $version, notes: $notes, platforms: {"darwin-aarch64": {signature: $signature, url: $url}}}'
}

# check-latest <version> <latest.json>: it offers that version, from that tag.
check_latest() {
    local version="$1" file="$2"
    jq -e --arg version "$version" --arg url "$(archive_url "$version")" \
        '.version == $version and .platforms["darwin-aarch64"].url == $url' "$file" >/dev/null ||
        fail "$file does not offer version $version and its asset"
}

# check-signature <tauri config> <archive> <signature file> <version>: the updater in the app will
# accept this archive. The Tauri CLI only warns when the private key is not the pair of the public one.
check_signature() {
    local config="$1" archive="$2" signature="$3" version="$4" work
    work="$(mktemp -d)"
    jq -r '.plugins.updater.pubkey' "$config" | base64 --decode >"$work/key.pub"
    base64 --decode <"$signature" >"$work/archive.minisig"
    minisign -V -p "$work/key.pub" -x "$work/archive.minisig" -m "$archive" ||
        fail "$archive is not signed with the key of $config"
    grep -q "^trusted comment:.*$(printf '\t')version:${version//./\\.}\$" "$work/archive.minisig" ||
        fail "The signature of $archive does not name version $version"
    rm -r "$work"
}

command="${1:-}"
shift || true
case "$command" in
plan) plan "$@" ;;
require) require "$@" ;;
notes) notes "$@" ;;
latest-json) latest_json "$@" ;;
check-latest) check_latest "$@" ;;
check-signature) check_signature "$@" ;;
*) fail "Unknown command: $command" ;;
esac
