#!/usr/bin/env bash
# Isolated test for the files part of deploy/deploy.sh's backup (deploy/lib.sh): fake HOME,
# never touches this host or the real data.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export HOME="$tmp/home"
mkdir -p "$HOME"
. deploy/lib.sh

fail() { echo "FAIL: $*" >&2; exit 1; }
assert_eq() { [ "$1" = "$2" ] || fail "$3: expected [$2], got [$1]"; }

home="$tmp/data/zirkular"
backups="$tmp/data/zirkular-backups"
mkdir -p "$home/issue-files/ab" "$home/attachments/cd" "$backups"
printf 'issue bytes' >"$home/issue-files/ab/abcdef"
printf 'half an upload' >"$home/issue-files/.tmp-1234"
printf 'request bytes' >"$home/attachments/cd/cdef01"
printf 'half a request upload' >"$home/attachments/.tmp-5678"
(umask 077; printf 'vapid secret' >"$home/push-vapid.key")
prefix="$backups/20240101-000000"

# 1. The backup holds both folders, not the unfinished uploads, and survives the originals' removal.
backup_file_dirs "$home" "$prefix"
assert_eq "$(cat "$prefix.issue-files/ab/abcdef")" "issue bytes" "backup has the issue file"
assert_eq "$(cat "$prefix.attachments/cd/cdef01")" "request bytes" "backup has the request attachment"
[ ! -e "$prefix.issue-files/.tmp-1234" ] || fail "an unfinished issue-file upload was backed up"
[ ! -e "$prefix.attachments/.tmp-5678" ] || fail "an unfinished attachment upload was backed up"
[ -e "$home/issue-files/.tmp-1234" ] || fail "the backup touched the live temp file"
assert_eq "$(cat "$prefix.push-vapid.key")" "vapid secret" "backup has the VAPID key"
assert_eq "$(stat -c %a "$prefix.push-vapid.key")" "600" "the VAPID key backup stays private"
rm -rf "$home/issue-files" "$home/attachments"
assert_eq "$(cat "$prefix.issue-files/ab/abcdef")" "issue bytes" "issue-files backup survives the sweep of the original"
assert_eq "$(cat "$prefix.attachments/cd/cdef01")" "request bytes" "attachments backup survives the sweep of the original"

# 2. A folder that does not exist yet has no backup and is no error; the other one still is backed up.
mkdir -p "$home/attachments/ef"
printf 'later' >"$home/attachments/ef/ef0123"
backup_file_dirs "$home" "$backups/partial"
[ ! -e "$backups/partial.issue-files" ] || fail "a backup directory for no issue files"
assert_eq "$(cat "$backups/partial.attachments/ef/ef0123")" "later" "the existing folder is backed up"
rm -rf "$home/attachments"
backup_file_dirs "$home" "$backups/none"
[ ! -e "$backups/none.issue-files" ] && [ ! -e "$backups/none.attachments" ] || fail "a backup directory for no files"

rm -rf "$backups"/*

# 3. Retention removes an old database backup together with the files of both folders.
for n in 1 2 3 4; do
  mkdir -p "$backups/2024010$n.issue-files" "$backups/2024010$n.attachments"
  touch -d "2024-01-0$n" "$backups/2024010$n.db" "$backups/2024010$n.push-vapid.key"
done
prune_backups "$backups" 2
assert_eq "$(cd "$backups" && ls -1 | sort | tr '\n' ' ')" "20240103.attachments 20240103.db 20240103.issue-files 20240103.push-vapid.key 20240104.attachments 20240104.db 20240104.issue-files 20240104.push-vapid.key " "the last 2 backups stay, with their files"
echo "backup tests: ok"
