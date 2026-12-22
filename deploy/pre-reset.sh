#!/usr/bin/env bash
# Replace the pre (dev) database and attached files with a copy of prod. Pre data is volatile.
# Pre-only members and their password hashes survive, and agent tokens for every agent
# in the new pre are carried over from the old pre. Sessions, devices and codes are
# dropped; a prod token, session or phone never works on pre.
# Pre-only members go into the log too, so a rebuild of the projections keeps them (law 1).
# Their events are written from the old pre's rows, not copied from its log, which has none
# for a member an earlier reset carried. Their personal projects are not carried over.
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
  # Members only pre had come in to the first workspace, and the ended ones leave it. A prod
  # without workspaces has no such table yet: its migration gives every member a membership
  # when pre starts.
  memberships=""
  if [ "$(sqlite3 "$old" "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'memberships';")" = 1 ]; then
    memberships="CREATE TEMP VIEW joining AS SELECT m.*, w.id AS workspace_id
FROM pre_only m, (SELECT id FROM main.workspaces ORDER BY rowid LIMIT 1) w;
INSERT INTO events (at, actor, kind, payload, workspace_id)
SELECT created_at, 'system', 'workspace.member_added',
  json_object('id', workspace_id, 'member', id, 'role', 'member'), workspace_id
FROM joining ORDER BY created_at, id;
INSERT INTO events (at, actor, kind, payload, workspace_id)
SELECT revoked_at, 'system', 'workspace.member_removed',
  json_object('id', workspace_id, 'member', id), workspace_id
FROM joining WHERE revoked_at IS NOT NULL ORDER BY created_at, id;
INSERT INTO memberships (workspace_id, member_id, role, joined_at, ended_at)
SELECT workspace_id, id, 'member', created_at, revoked_at FROM joining;"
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
CREATE TEMP VIEW pre_only AS SELECT * FROM main.members WHERE id NOT IN (SELECT id FROM prod_members);
INSERT INTO events (at, actor, kind, payload)
SELECT created_at, 'system', 'member.joined',
  json_object('id', id, 'kind', kind, 'name', name, 'short', short, 'avatar', avatar,
    'email', email, 'role', role)
FROM pre_only ORDER BY created_at, id;
INSERT INTO events (at, actor, kind, payload)
SELECT revoked_at, 'system', 'member.revoked', json_object('id', id)
FROM pre_only WHERE revoked_at IS NOT NULL ORDER BY created_at, id;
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
