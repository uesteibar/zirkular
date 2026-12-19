#!/usr/bin/env bash
# Isolated test for the file part of deploy/deploy.sh's backup (deploy/lib.sh): fake HOME,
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
mkdir -p "$home/attachments/ab" "$backups"
printf 'attached bytes' >"$home/attachments/ab/abcdef"
printf 'half an upload' >"$home/attachments/.tmp-1234"

# 1. The backup holds the files, not the unfinished uploads, and survives the original's removal.
backup_attachments "$home" "$backups/20240101-000000.attachments"
assert_eq "$(cat "$backups/20240101-000000.attachments/ab/abcdef")" "attached bytes" "backup has the file"
[ ! -e "$backups/20240101-000000.attachments/.tmp-1234" ] || fail "an unfinished upload was backed up"
[ -e "$home/attachments/.tmp-1234" ] || fail "the backup touched the live temp file"
rm -rf "$home/attachments"
assert_eq "$(cat "$backups/20240101-000000.attachments/ab/abcdef")" "attached bytes" "backup survives the sweep of the original"

# 2. No files yet (nothing attached so far): nothing to back up, no error.
backup_attachments "$home" "$backups/none.attachments"
[ ! -e "$backups/none.attachments" ] || fail "a backup directory for no files"

rm -rf "$backups"/*

# 3. Retention removes an old database backup together with its files.
for n in 1 2 3 4; do
  touch -d "2024-01-0$n" "$backups/2024010$n.db"
  mkdir -p "$backups/2024010$n.attachments"
  touch -d "2024-01-0$n" "$backups/2024010$n.db"
done
prune_backups "$backups" 2
assert_eq "$(cd "$backups" && ls -1 | sort | tr '\n' ' ')" "20240103.attachments 20240103.db 20240104.attachments 20240104.db " "the last 2 backups stay, with their files"
echo "backup tests: ok"
