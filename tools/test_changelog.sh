#!/usr/bin/env bash
# Tests of changelog.sh with made-up lists, then its check of the repo's three. A part of `just verify`;
# desktop/release/test.sh runs it too, so it keeps to what bash 3.2 has.
set -uo pipefail

tools="$(cd "$(dirname "$0")" && pwd)"
changelog="$tools/changelog.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

failed() {
    printf 'FAIL %s\n' "$1"
    failures=$((failures + 1))
}

# check <name> <expected status> <expected output, stdout and stderr together> <args of changelog.sh...>
check() {
    local name="$1" status="$2" expected="$3" output actual
    shift 3
    output="$("$changelog" "$@" 2>&1)"
    actual=$?
    if [ "$actual" != "$status" ] || [ "$output" != "$expected" ]; then
        failed "$(printf '%s\n  expected (%s): %s\n  got      (%s): %s' "$name" "$status" "$expected" "$actual" "$output")"
    fi
}

entry() { # entry <version> [changes] [fixes]
    local changes="${2:-}"
    # Not a ${2:-...} default: bash 3.2 keeps the backslashes of its quotes.
    [ -n "$changes" ] || changes="[{\"title\": \"T $1\", \"text\": \"Text $1.\"}]"
    printf '{"version": "%s", "date": "2026-05-01", "changes": %s, "fixes": %s}' \
        "$1" "$changes" "${3:-false}"
}
list() { # list <file> <entry>...
    local file="$1" joined
    shift
    joined=$(IFS=,; echo "$*")
    printf '{"releases": [%s]}' "$joined" >"$file"
}

good="$work/good.json"
list "$good" "$(entry 1.10.0)" "$(entry 1.2.0 '[{"title": "A", "text": "One."}, {"title": "B", "text": "Two."}]' true)" \
    "$(entry 1.1.0 '[]' true)"
check 'a good list passes, versions compared as numbers' 0 '' check "$good"
list "$work/empty.json"
check 'a list with no release yet passes' 0 '' check "$work/empty.json"

# refused <name> <why> <entry>...
refused() {
    local name="$1" why="$2"
    shift 2
    list "$work/bad.json" "$@"
    check "$name" 1 "::error::$work/bad.json: $why" check "$work/bad.json"
}
for version in 1.2 v1.2.3 1.2.3-rc1 01.2.3; do
    refused "version $version" "$version is not a version like 1.2.3" "$(entry "$version")"
done
refused 'a repeated version' '1.2.0 is repeated or out of order: newest first' "$(entry 1.2.0)" "$(entry 1.2.0)"
refused 'an older one first' '1.10.0 is repeated or out of order: newest first' "$(entry 1.2.0)" "$(entry 1.10.0)"
refused 'no date' '1.0.0: the date must look like 2026-12-28' '{"version": "1.0.0", "changes": [], "fixes": true}'
refused 'an empty title' '1.0.0: every change needs a title and a text' "$(entry 1.0.0 '[{"title": " ", "text": "x"}]')"
refused 'a missing text' '1.0.0: every change needs a title and a text' "$(entry 1.0.0 '[{"title": "x"}]')"
refused 'nothing to say' '1.0.0: no changes, so "fixes" must be true' "$(entry 1.0.0 '[]' false)"
refused 'no fixes' '1.0.0: "fixes" must be true or false' '{"version": "1.0.0", "date": "2026-05-01", "changes": []}'
echo '{"releases": ' >"$work/bad.json"
check 'not JSON' 1 "::error::$work/bad.json is not JSON with a \"releases\" list" check "$work/bad.json"
echo '{}' >"$work/bad.json"
check 'no list' 1 "::error::$work/bad.json is not JSON with a \"releases\" list" check "$work/bad.json"
check 'a missing file' 1 "::error::no file at $work/nowhere.json" check "$work/nowhere.json"
list "$work/bad.json" "$(entry 1.2)"
check 'every file named is checked' 1 "::error::$work/bad.json: 1.2 is not a version like 1.2.3" check "$good" "$work/bad.json"

check 'notes are the entry as Markdown' 0 '- **A**: One.
- **B**: Two.

And a bunch of bug fixes.' notes "$good" 1.2.0
check 'text is the entry without Markdown' 0 '• T 1.10.0: Text 1.10.0.' text "$good" 1.10.0
check 'only fixes' 0 'And a bunch of bug fixes.' notes "$good" 1.1.0
for command in notes text recent; do
    check "$command of a version with no entry" 1 \
        "::error::$good has no entry for 1.3.0: add it before tagging" "$command" "$good" 1.3.0
done
check 'a bad file renders nothing' 1 "::error::$work/bad.json: 1.2 is not a version like 1.2.3" notes "$work/bad.json" 1.2

versions() { "$changelog" recent "$@" | jq -r '[.[].version] | join(" ")'; }
[ "$(versions "$good" 1.2.0)" = "1.2.0 1.1.0" ] || failed 'recent starts at the version, not above it'
[ "$("$changelog" recent "$good" 1.1.0 | jq -c .)" = "$(jq -c '.releases[2:]' "$good")" ] \
    || failed 'recent keeps the entries as they are'
entries=()
for n in 12 11 10 9 8 7 6 5 4 3 2 1; do entries+=("$(entry "1.$n.0")"); done
list "$work/long.json" "${entries[@]}"
[ "$(versions "$work/long.json" 1.12.0)" = "1.12.0 1.11.0 1.10.0 1.9.0 1.8.0 1.7.0 1.6.0 1.5.0 1.4.0 1.3.0" ] \
    || failed 'recent keeps the newest ten'
big=$(printf 'é%.0s' $(seq 1 6000)) # 12 kB each, and half as many characters
entries=()
long_change="[{\"title\": \"T\", \"text\": \"$big\"}]"
for n in 3 2 1; do entries+=("$(entry "1.$n.0" "$long_change")"); done
list "$work/big.json" "${entries[@]}"
[ "$(versions "$work/big.json" 1.3.0)" = "1.3.0 1.2.0" ] || failed 'recent stays within its size, counted in bytes'
huge_change="[{\"title\": \"T\", \"text\": \"$big$big$big\"}]"
entries=("$(entry 1.0.0 "$huge_change")")
list "$work/huge.json" "${entries[@]}"
[ "$(versions "$work/huge.json" 1.0.0)" = "" ] || failed 'recent leaves out one entry that is too large by itself'

check "the repo's lists" 0 '' check "$tools/../changelog.json" "$tools/../android/changelog.json" \
    "$tools/../desktop/changelog.json"

if [ "$failures" -gt 0 ]; then
    echo "changelog.sh: $failures failed"
    exit 1
fi
echo 'changelog.sh: all passed'
