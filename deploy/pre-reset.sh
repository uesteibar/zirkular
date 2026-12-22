#!/usr/bin/env bash
# Replace the pre (dev) database and attached files with a copy of prod. Pre data is volatile.
# Pre-only members and their password hashes survive, and agent tokens for every agent
# in the new pre are carried over from the old pre. Sessions, devices and codes are
# dropped; a prod token, session or phone never works on pre.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
src="$HOME/.local/share/zirkular/zirkular.db"
pre="$HOME/.local/share/zirkular-pre"
old="$pre/zirkular.db"
carrydir=""
cleanup() {
  if [ -n "$carrydir" ]; then rm -rf "$carrydir"; fi
}
trap cleanup EXIT

mkdir -p "$pre"
systemctl --user stop zirkular-pre.service 2>/dev/null || true

carry=""
if [ -f "$old" ] \
  && sqlite3 "$old" "SELECT (SELECT count(*) FROM members), (SELECT count(*) FROM tokens), (SELECT count(*) FROM credentials);" >/dev/null 2>&1 \
  && carrydir=$(mktemp -d "$pre/.pre-reset.XXXXXX") \
  && carry="$carrydir/zirkular.db" \
  && sqlite3 "$old" ".backup '$carry'" 2>/dev/null; then
  :
else
  carry=""
  echo "pre reset: old pre database missing or unreadable; carrying over nothing" >&2
fi

rm -f "$old" "$old-wal" "$old-shm"
sqlite3 "$src" ".backup '$old'"
copy_file_dirs "$(dirname "$src")" "$pre"
if [ -n "$carry" ]; then
  carry_sql=${carry//\'/\'\'}
  # Members only pre had come in to the first workspace. A prod without workspaces has no
  # such table yet: its migration gives every member a membership when pre starts.
  memberships=""
  if [ "$(sqlite3 "$old" "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'memberships';")" = 1 ]; then
    memberships="INSERT INTO memberships (workspace_id, member_id, role, joined_at, ended_at)
SELECT w.id, m.id, 'member', m.created_at, m.revoked_at
FROM main.members m, (SELECT id FROM main.workspaces ORDER BY rowid LIMIT 1) w
WHERE m.id NOT IN (SELECT id FROM prod_members);"
  fi
  sqlite3 "$old" <<SQL
BEGIN IMMEDIATE;
CREATE TEMP TABLE prod_members AS SELECT id FROM main.members;
DELETE FROM sessions;
DELETE FROM tokens;
DELETE FROM codes;
ATTACH DATABASE '$carry_sql' AS old;
INSERT INTO members (id, kind, name, short, avatar, email, role, created_at, revoked_at)
SELECT o.id, o.kind, o.name, o.short, o.avatar, o.email, o.role, o.created_at, o.revoked_at
FROM old.members o
WHERE NOT EXISTS (SELECT 1 FROM main.members m WHERE m.id = o.id)
  AND (o.email IS NULL OR NOT EXISTS (SELECT 1 FROM main.members m WHERE m.email = o.email));
INSERT OR IGNORE INTO credentials (member_id, password_hash)
SELECT c.member_id, c.password_hash
FROM old.credentials c
JOIN main.members m ON m.id = c.member_id
WHERE c.member_id NOT IN (SELECT id FROM prod_members);
INSERT INTO tokens (secret_hash, member_id, created_at)
SELECT t.secret_hash, t.member_id, t.created_at
FROM old.tokens t
JOIN main.members m ON m.id = t.member_id AND m.kind = 'agent';
$memberships
COMMIT;
DETACH DATABASE old;
SQL
else
  sqlite3 "$old" "DELETE FROM sessions; DELETE FROM tokens; DELETE FROM codes;"
fi
drop_devices "$old"
systemctl --user start zirkular-pre.service
echo "pre reset from prod: $(sqlite3 "$old" 'select count(*) from events') events"
