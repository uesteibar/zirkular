#!/usr/bin/env bash
# The changelog lists: what each release of a platform brings, newest first. `changelog.json` is the
# server's, `android/changelog.json` and `desktop/changelog.json` are the apps'. Every release workflow
# asks this script for its version's entry, so a tag without one is refused. Tests: test_changelog.sh.
# The Mac release runs it too, so it keeps to what bash 3.2 has.
#
#   changelog.sh check <file>...            the files are well formed
#   changelog.sh notes <file> <version>     that release as Markdown, for the GitHub release
#   changelog.sh text <file> <version>      the same as plain text, for the Mac's update dialog
#   changelog.sh recent <file> <version>    the newest entries up to that release, for release.json
set -euo pipefail

# `release.json` is refused over 64 kB (MAX_CHANNEL_FILE, src/releases.rs): its list stays well under.
RECENT_ENTRIES=10
RECENT_BYTES=32768
FIXES_LINE='And a bunch of bug fixes.'

fail() {
    echo "::error::$*" >&2
    exit 1
}

# What is wrong with the first entry that is wrong; nothing when all are right.
PROBLEM='
def blank: (type != "string") or test("^\\s*$");
def parts: split(".") | map(tonumber);
def version: type == "string" and test("^(0|[1-9][0-9]*)([.](0|[1-9][0-9]*)){2}$");
def wrong($newer):
    if (.version | version | not) then "\(.version) is not a version like 1.2.3"
    elif $newer != null and (.version | parts) >= ($newer | parts)
    then "\(.version) is repeated or out of order: newest first"
    elif (.date | (type != "string") or (test("^[0-9]{4}-[0-9]{2}-[0-9]{2}$") | not))
    then "\(.version): the date must look like 2026-12-28"
    elif (.fixes | type) != "boolean" then "\(.version): \"fixes\" must be true or false"
    elif (.changes | type) != "array" or any(.changes[]; (.title | blank) or (.text | blank))
    then "\(.version): every change needs a title and a text"
    elif .changes == [] and (.fixes | not) then "\(.version): no changes, so \"fixes\" must be true"
    else empty end;
.releases as $all
| first(range($all | length) as $i | $all[$i] | wrong(if $i == 0 then null else $all[$i - 1].version end))'

check() {
    local file problem
    for file in "$@"; do
        [ -f "$file" ] || fail "no file at $file"
        jq -e '.releases | type == "array"' "$file" >/dev/null 2>&1 \
            || fail "$file is not JSON with a \"releases\" list"
        problem=$(jq -r "$PROBLEM" "$file")
        [ -z "$problem" ] || fail "$file: $problem"
    done
}

# entry <file> <version> <jq filter of the entry>
entry() {
    check "$1"
    jq -e --arg version "$2" 'any(.releases[]; .version == $version)' "$1" >/dev/null \
        || fail "$1 has no entry for $2: add it before tagging"
    jq -r --arg version "$2" --arg fixes "$FIXES_LINE" \
        ".releases[] | select(.version == \$version) | $3" "$1"
}

# lines <file> <version> <jq string of one change>
lines() {
    entry "$1" "$2" "[([.changes[] | $3] | join(\"\\n\")), (if .fixes then \$fixes else \"\" end)]
        | map(select(. != \"\")) | join(\"\\n\\n\")"
}

recent() {
    entry "$1" "$2" empty
    jq --arg version "$2" --argjson entries "$RECENT_ENTRIES" --argjson bytes "$RECENT_BYTES" '
        .releases | .[map(.version) | index($version):][:$entries]
        | until((tojson | utf8bytelength) <= $bytes; .[:-1])' "$1"
}

case "${1:-}" in
    check) check "${@:2}" ;;
    notes) lines "${2:?file}" "${3:?version}" '"- **\(.title)**: \(.text)"' ;;
    text) lines "${2:?file}" "${3:?version}" '"• \(.title): \(.text)"' ;;
    recent) recent "${2:?file}" "${3:?version}" ;;
    *) fail "usage: changelog.sh check <file>... | notes|text|recent <file> <version>" ;;
esac
