#!/usr/bin/env bash
# Swap back to bin/zirkular.prev, restart, check health, report the SHA now running.
#   deploy/rollback.sh [prod|pre|test]     (default prod)
# The binary being replaced becomes the new .prev, so a second rollback rolls forward again.
# Refused once the database has had two workspaces and the previous binary knows none: it would
# show everything in them to everyone.
# Refused at once, whatever the env, while a ship or another rollback holds the lock (lib.sh).
set -euo pipefail
cd "$(dirname "$0")/.."
. deploy/lib.sh
load_env "${1:-prod}"
lock_ship rollback

WORKSPACES_SCHEMA=29 # the first migration with workspaces

# The newest schema a binary knows, read from the database it makes in an empty home; 0 when it
# makes none.
schema_of() {
  local scratch known
  scratch=$(mktemp -d) || return
  ZIRKULAR_HOME="$scratch" "$1" init >/dev/null 2>&1 || true
  known=$(sqlite3 "$scratch/zirkular.db" "SELECT max(version) FROM schema_migrations;" 2>/dev/null) || true
  rm -rf "${scratch:?}"
  echo "${known:-0}"
}

# How many workspaces a database has, the deleted ones too: their history is still in its log.
workspaces_in() {
  local tables
  [ -f "$1" ] || { echo 0; return; }
  tables=$(sqlite3 "$1" "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'workspaces';") || return
  if [ "$tables" = 0 ]; then echo 0; else sqlite3 "$1" "SELECT count(*) FROM workspaces;"; fi
}

workspaces=$(workspaces_in "$home/zirkular.db")
if [ "$workspaces" -ge 2 ] && [ -f "$prev" ]; then
  known=$(schema_of "$prev")
  if [ "$known" -lt "$WORKSPACES_SCHEMA" ]; then
    echo "ERROR: $env has $workspaces workspaces (deleted ones count) and the previous binary is from before workspaces (schema $known, they came with $WORKSPACES_SCHEMA): it would show everything in them to everyone. Nothing was changed. Do not roll back, fix forward: repair it on main and ship again." >&2
    exit 1
  fi
fi

if swap_back; then
  echo "rolled back $env: sha $running_sha healthy on 127.0.0.1:$port ($health_body)"
else
  echo "ERROR: $env is not healthy after the swap (sha ${running_sha:-?}; last: $health_body). Check: journalctl --user -u $name.service" >&2
  exit 1
fi
