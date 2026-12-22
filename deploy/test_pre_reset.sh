#!/usr/bin/env bash
# Isolated regression test for deploy/pre-reset.sh: fake HOME and systemctl, never
# touches this host or the real prod/pre databases. It builds the checkout's binary,
# which migrates and rebuilds what the reset made.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
# Before HOME changes: the toolchain lives under the real one.
cargo build --quiet
bin="${CARGO_TARGET_DIR:-$root/target}/debug/zirkular"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export HOME="$tmp/home"
mkdir -p "$HOME/bin"
cat >"$HOME/bin/systemctl" <<'EOF'
#!/usr/bin/env bash
exit 0
EOF
chmod +x "$HOME/bin/systemctl"
export PATH="$HOME/bin:$PATH"

prod="$HOME/.local/share/zirkular/zirkular.db"
pre="$HOME/.local/share/zirkular-pre/zirkular.db"
migrations=("$root"/src/store/sqlite/migrations/*.sql)

fail() { echo "FAIL: $*" >&2; exit 1; }
assert_eq() {
  [ "$1" = "$2" ] || fail "$3: expected [$2], got [$1]"
}
q() { sqlite3 "$1" "$2"; }

make_db() { # path [migration to stop before]
  local path=$1 stop=${2:-}
  mkdir -p "$(dirname "$path")"
  rm -f "$path" "$path-wal" "$path-shm"
  local f name
  sqlite3 "$path" "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL);"
  for f in "${migrations[@]}"; do
    name=$(basename "$f")
    [ "$name" = "$stop" ] && break
    sqlite3 "$path" <"$f"
    sqlite3 "$path" "INSERT INTO schema_migrations (version, applied_at) VALUES ($((10#${name%%_*})), 1);"
  done
}

seed_prod() { # [migration to stop before]
  make_db "$prod" "${1:-}"
  sqlite3 "$prod" <<'SQL'
INSERT INTO events (at, actor, kind, payload) VALUES
  (1, 'system', 'member.joined',
   '{"id":"m_prod_agent","kind":"agent","name":"Prod Agent","short":"Prod","avatar":"a","email":null,"role":null}'),
  (2, 'system', 'member.joined',
   '{"id":"m_prod_human","kind":"human","name":"Prod Human","short":"Prod","avatar":"b","email":"prod@example.test","role":"Admin"}');
INSERT INTO members (id, kind, name, short, avatar, email, role, created_at)
VALUES ('m_prod_agent', 'agent', 'Prod Agent', 'Prod', 'a', NULL, NULL, 1),
       ('m_prod_human', 'human', 'Prod Human', 'Prod', 'b', 'prod@example.test', 'Admin', 2);
INSERT INTO credentials (member_id, password_hash) VALUES ('m_prod_human', 'prod-password-hash');
INSERT INTO tokens (secret_hash, member_id, created_at) VALUES ('prod-agent-token', 'm_prod_agent', 1);
INSERT INTO sessions (secret_hash, member_id, created_at, expires_at)
VALUES ('prod-session', 'm_prod_human', 1, 9999999999999);
INSERT INTO codes (code_hash, kind, created_by, created_at, expires_at)
VALUES ('prod-code', 'connect', 'm_prod_human', 1, 9999999999999);
SQL
  if has_table "$prod" workspaces; then
    sqlite3 "$prod" "INSERT INTO workspaces (id, name, slug, created_at)
      VALUES ('w_first', 'Zirkular', 'zirkular', 1), ('w_second', 'Home', 'home', 2);
      INSERT INTO memberships (workspace_id, member_id, role, joined_at)
      VALUES ('w_first', 'm_prod_human', 'owner', 2), ('w_first', 'm_prod_agent', 'member', 1);
      INSERT INTO events (at, actor, kind, payload, workspace_id) VALUES
        (1, 'system', 'workspace.created', '{\"id\":\"w_first\",\"name\":\"Zirkular\",\"slug\":\"zirkular\"}', 'w_first'),
        (1, 'system', 'workspace.created', '{\"id\":\"w_second\",\"name\":\"Home\",\"slug\":\"home\"}', 'w_second'),
        (2, 'system', 'workspace.member_added', '{\"id\":\"w_first\",\"member\":\"m_prod_human\",\"role\":\"owner\"}', 'w_first'),
        (2, 'system', 'workspace.member_added', '{\"id\":\"w_first\",\"member\":\"m_prod_agent\",\"role\":\"member\"}', 'w_first');"
  fi
  if has_devices "$prod"; then
    sqlite3 "$prod" "INSERT INTO devices (id, member_id, name, platform, secret_hash, created_at, last_used_at)
      VALUES ('d_prod', 'm_prod_human', 'Prod Phone', 'android', 'prod-device-token', 1, 1);"
  fi
  if has_table "$prod" push_subscriptions; then
    sqlite3 "$prod" "INSERT INTO push_subscriptions (id, member_id, endpoint, p256dh, auth, device_id, session_hash, created_at)
      VALUES ('pd_prod', 'm_prod_human', 'https://push.example.test/prod-phone', x'04', x'00', 'd_prod', NULL, 1),
             ('pb_prod', 'm_prod_human', 'https://push.example.test/prod-browser', x'04', x'00', NULL, 'prod-session', 1);"
  fi
}

has_table() { [ "$(q "$1" "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = '$2';")" = 1 ]; }
has_devices() { has_table "$1" devices; }

seed_old_pre() {
  make_db "$pre"
  sqlite3 "$pre" <<'SQL'
INSERT INTO events (at, actor, kind, payload) VALUES (2, 'system', 'member.joined', '{}');
INSERT INTO members (id, kind, name, short, avatar, email, role, created_at)
VALUES ('m_prod_agent', 'agent', 'Renamed on pre', 'Ren', 'z', NULL, NULL, 1),
       ('m_prod_human', 'human', 'Prod Human', 'Prod', 'b', 'prod@example.test', 'Admin', 2),
       ('m_lark', 'agent', 'Lark', 'Lark', 'l', NULL, NULL, 3),
       ('m_test_human', 'human', 'Test Human', 'Test', 't', 'test@example.test', 'Member', 4);
UPDATE members SET revoked_at = 9 WHERE id = 'm_lark';
INSERT INTO credentials (member_id, password_hash)
VALUES ('m_prod_human', 'pre-password-hash'), ('m_test_human', 'test-password-hash');
INSERT INTO tokens (secret_hash, member_id, created_at)
VALUES ('pre-prod-agent-token', 'm_prod_agent', 1),
       ('lark-token', 'm_lark', 3),
       ('human-token', 'm_test_human', 4),
       ('orphan-token', 'm_missing', 5);
INSERT INTO sessions (secret_hash, member_id, created_at, expires_at)
VALUES ('pre-session', 'm_test_human', 1, 9999999999999);
INSERT INTO codes (code_hash, kind, created_by, created_at, expires_at)
VALUES ('pre-code', 'connect', 'm_test_human', 1, 9999999999999);
INSERT INTO devices (id, member_id, name, platform, secret_hash, created_at, last_used_at)
VALUES ('d_pre', 'm_test_human', 'Pre Phone', 'android', 'pre-device-token', 1, 1);
INSERT INTO push_subscriptions (id, member_id, endpoint, p256dh, auth, device_id, session_hash, created_at)
VALUES ('pd_pre', 'm_test_human', 'https://push.example.test/pre-phone', x'04', x'00', 'd_pre', NULL, 1);
SQL
}

prod_files="$HOME/.local/share/zirkular/issue-files"
pre_files="$HOME/.local/share/zirkular-pre/issue-files"
mkdir -p "$prod_files/ab"
printf 'attached bytes' >"$prod_files/ab/abcdef"
printf 'half an upload' >"$prod_files/.tmp-1234"
prod_requests="$HOME/.local/share/zirkular/attachments"
pre_requests="$HOME/.local/share/zirkular-pre/attachments"
mkdir -p "$prod_requests/cd"
printf 'request bytes' >"$prod_requests/cd/cdef01"
printf 'half a request upload' >"$prod_requests/.tmp-5678"

# 1. A normal reset keeps pre-only members, their credentials and agent tokens.
seed_prod
seed_old_pre
mkdir -p "$pre_files/zz" && echo stray >"$pre_files/zz/zzzz"
mkdir -p "$pre_requests/zz" && echo stray >"$pre_requests/zz/zzzz"
out="$(deploy/pre-reset.sh 2>&1)"
grep -q "missing or unreadable" <<<"$out" && fail "normal reset warned: $out"
assert_eq "$(cat "$pre_files/ab/abcdef")" "attached bytes" "pre gets prod's attached files"
assert_eq "$(stat -c %h "$pre_files/ab/abcdef")" 1 "pre has its own copy, not a link to prod's file"
[ ! -e "$pre_files/zz" ] || fail "pre kept a file that prod does not have"
[ ! -e "$pre_files/.tmp-1234" ] || fail "an unfinished upload was copied"
assert_eq "$(cat "$prod_files/ab/abcdef")" "attached bytes" "prod files untouched"
assert_eq "$(cat "$pre_requests/cd/cdef01")" "request bytes" "pre gets prod's request attachments"
assert_eq "$(stat -c %h "$pre_requests/cd/cdef01")" 1 "pre has its own copy of the request attachment"
[ ! -e "$pre_requests/zz" ] || fail "pre kept a request attachment that prod does not have"
[ ! -e "$pre_requests/.tmp-5678" ] || fail "an unfinished request upload was copied"
assert_eq "$(cat "$prod_requests/cd/cdef01")" "request bytes" "prod request attachments untouched"
assert_eq "$(q "$pre" "SELECT group_concat(id || ':' || name, '|') FROM (SELECT id, name FROM members ORDER BY id);")" \
  "m_lark:Lark|m_prod_agent:Prod Agent|m_prod_human:Prod Human|m_test_human:Test Human" \
  "members after reset"
assert_eq "$(q "$pre" "SELECT count(*) FROM (SELECT id FROM members GROUP BY id HAVING count(*) > 1);")" "0" \
  "duplicate member ids"
assert_eq "$(q "$pre" "SELECT group_concat(member_id || ':' || password_hash, '|') FROM (SELECT member_id, password_hash FROM credentials ORDER BY member_id);")" \
  "m_prod_human:prod-password-hash|m_test_human:test-password-hash" \
  "credentials after reset"
assert_eq "$(q "$pre" "SELECT group_concat(secret_hash || ':' || member_id, '|') FROM (SELECT secret_hash, member_id FROM tokens ORDER BY secret_hash);")" \
  "lark-token:m_lark|pre-prod-agent-token:m_prod_agent" \
  "tokens after reset"
assert_eq "$(q "$pre" "SELECT group_concat(member_id || ':' || workspace_id || ':' || role || ':' || coalesce(ended_at, ''), '|') FROM (SELECT * FROM memberships ORDER BY member_id);")" \
  "m_lark:w_first:member:9|m_prod_agent:w_first:member:|m_prod_human:w_first:owner:|m_test_human:w_first:member:" \
  "memberships after reset: who only pre had is in the first workspace"
assert_eq "$(q "$pre" "SELECT count(*) FROM sessions;")" "0" "sessions dropped"
assert_eq "$(q "$pre" "SELECT count(*) FROM codes;")" "0" "codes dropped"
assert_eq "$(q "$pre" "SELECT count(*) FROM devices;")" "0" "devices dropped, prod's and pre's alike"
assert_eq "$(q "$pre" "SELECT count(*) FROM push_subscriptions;")" "0" "push subscriptions dropped, prod's and pre's alike"
prod_head="$(q "$prod" "SELECT max(seq) FROM events;")"
log="SELECT seq, at, actor, kind, payload FROM events WHERE seq <= $prod_head ORDER BY seq;"
assert_eq "$(q "$pre" "$log")" "$(q "$prod" "$log")" "prod's events, unchanged"
assert_eq "$(q "$pre" "SELECT group_concat(kind || ':' || who, '|') FROM (SELECT kind, coalesce(json_extract(payload, '\$.member'), json_extract(payload, '\$.id')) AS who FROM events WHERE seq > $prod_head ORDER BY kind, who);")" \
  "member.joined:m_lark|member.joined:m_test_human|member.revoked:m_lark|workspace.member_added:m_lark|workspace.member_added:m_test_human|workspace.member_removed:m_lark" \
  "the only new events are those of the members only pre had"

# 2. Missing old pre database: fall back to prod members only, with one-line warning.
rm -rf "$HOME/.local/share/zirkular-pre"
seed_prod
out="$(deploy/pre-reset.sh 2>&1)"
assert_eq "$(grep -c "missing or unreadable" <<<"$out")" "1" "one warning when old pre is missing"
assert_eq "$(q "$pre" "SELECT group_concat(id || ':' || name, '|') FROM (SELECT id, name FROM members ORDER BY id);")" \
  "m_prod_agent:Prod Agent|m_prod_human:Prod Human" \
  "members after fallback (missing)"
assert_eq "$(q "$pre" "SELECT count(*) FROM tokens;")" "0" "no tokens after fallback (missing)"
assert_eq "$(q "$pre" "SELECT count(*) FROM devices;")" "0" "no devices after fallback (missing)"
assert_eq "$(q "$pre" "SELECT count(*) FROM push_subscriptions;")" "0" "no push subscriptions after fallback (missing)"

# 3. Unreadable old pre database: same fallback.
mkdir -p "$(dirname "$pre")"
echo "not a sqlite database" >"$pre"
out="$(deploy/pre-reset.sh 2>&1)"
assert_eq "$(grep -c "missing or unreadable" <<<"$out")" "1" "one warning when old pre is unreadable"
assert_eq "$(q "$pre" "SELECT group_concat(id || ':' || name, '|') FROM (SELECT id, name FROM members ORDER BY id);")" \
  "m_prod_agent:Prod Agent|m_prod_human:Prod Human" \
  "members after fallback (unreadable)"
assert_eq "$(q "$pre" "SELECT count(*) FROM tokens;")" "0" "no tokens after fallback (unreadable)"

# 4. Prod not yet migrated to devices (ship resets pre before prod deploys): the reset still works.
seed_prod 0023_devices.sql
seed_old_pre
out="$(deploy/pre-reset.sh 2>&1)" || fail "reset from a prod without devices failed: $out"
has_devices "$pre" && fail "pre got a devices table prod does not have"
assert_eq "$(q "$pre" "SELECT count(*) FROM sessions;")|$(q "$pre" "SELECT count(*) FROM codes;")" "0|0" \
  "sessions and codes dropped (prod without devices)"
rm -rf "$HOME/.local/share/zirkular-pre"
out="$(deploy/pre-reset.sh 2>&1)" || fail "fallback reset from a prod without devices failed: $out"

# 5. Prod not yet migrated to workspaces: the reset still works, and the migration adds the memberships.
seed_prod 0029_workspaces.sql
seed_old_pre
out="$(deploy/pre-reset.sh 2>&1)" || fail "reset from a prod without workspaces failed: $out"
assert_eq "$(q "$pre" "SELECT count(*) FROM members;")" "4" "members after reset (prod without workspaces)"

# 6. The new binary migrates and rebuilds what the reset made: who only pre had is still there,
# also after another rebuild and another reset. The old pre holds them in its projections alone,
# with no event, as earlier resets left them.
rebuild_pre() { # what
  # A row that names its issue by key alone, as migration 30 leaves them: the next start empties
  # every projection and replays the log.
  q "$pre" "INSERT INTO issue_labels (issue_key, label) VALUES ('ZIR-1', 'rebuild marker');"
  local out
  out="$("$bin" --home "$(dirname "$pre")" init 2>&1)" || fail "$1: init failed: $out"
  assert_eq "$(q "$pre" "SELECT count(*) FROM issue_labels;")" "0" "$1: the projections were rebuilt"
}
carried() { # what
  assert_eq "$(q "$pre" "SELECT group_concat(id || ':' || name || ':' || coalesce(revoked_at, ''), '|') FROM (SELECT * FROM members ORDER BY id);")" \
    "m_lark:Lark:9|m_prod_agent:Prod Agent:|m_prod_human:Prod Human:|m_test_human:Test Human:" "$1: members"
  assert_eq "$(q "$pre" "SELECT group_concat(member_id || ':' || password_hash, '|') FROM (SELECT * FROM credentials ORDER BY member_id);")" \
    "m_prod_human:prod-password-hash|m_test_human:test-password-hash" "$1: password hashes"
  assert_eq "$(q "$pre" "SELECT group_concat(secret_hash || ':' || id || ':' || kind, '|') FROM (SELECT * FROM tokens JOIN members ON id = member_id ORDER BY secret_hash);")" \
    "lark-token:m_lark:agent|pre-prod-agent-token:m_prod_agent:agent" "$1: agent tokens"
  assert_eq "$(q "$pre" "SELECT group_concat(member_id || ':' || slug || ':' || role || ':' || (ended_at IS NOT NULL), '|') FROM (SELECT * FROM memberships JOIN workspaces ON id = workspace_id ORDER BY member_id);")" \
    "m_lark:zirkular:member:1|m_prod_agent:zirkular:member:0|m_prod_human:zirkular:owner:0|m_test_human:zirkular:member:0" \
    "$1: memberships"
}
for stop in 0029_workspaces.sql ""; do
  what="prod ${stop:+before workspaces}"
  [ -n "$stop" ] || what="prod at the latest schema"
  seed_prod "$stop"
  seed_old_pre
  out="$(deploy/pre-reset.sh 2>&1)" || fail "$what: reset failed: $out"
  rebuild_pre "$what"
  carried "$what"
  rebuild_pre "$what, again"
  carried "$what, again"
  out="$(deploy/pre-reset.sh 2>&1)" || fail "$what: second reset failed: $out"
  rebuild_pre "$what, after a second reset"
  carried "$what, after a second reset"
done

echo "pre-reset tests: ok"
