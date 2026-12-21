#!/usr/bin/env bash
# Isolated test for deploy/preview.sh: fake HOME, systemctl, gh, ss, curl, route commands and a
# fake build that produces a stub binary. A throwaway git repo with a local "origin" stands in
# for GitHub. Never touches this host, the network, or the real prod/pre data.
set -euo pipefail
cd "$(dirname "$0")/.."
real="$(pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export HOME="$tmp/home"
export ZK_TEST_TMP="$tmp"
export ZK_HEALTH_WAIT=2
mkdir -p "$HOME/bin" "$tmp/gh" "$tmp/running"
export PATH="$HOME/bin:$PATH"
migrations=("$real"/src/store/sqlite/migrations/*.sql)

fail() { echo "FAIL: $*" >&2; exit 1; }
assert_eq() { [ "$1" = "$2" ] || fail "$3: expected [$2], got [$1]"; }
assert_has() { grep -qF -- "$2" <<<"$1" || fail "$3: [$2] not in: $1"; }
assert_not_has() { ! grep -qF -- "$2" <<<"$1" || fail "$3: [$2] should not be in: $1"; }
q() { sqlite3 "$1" "$2"; }

# ---- fakes ---------------------------------------------------------------------------------
cat >"$HOME/bin/systemctl" <<'EOF2'
#!/usr/bin/env bash
# Records every call. A "running" unit is a file named after its port holding the sha of its binary.
echo "$*" >>"$ZK_TEST_TMP/systemctl.log"
args=("$@"); unset 'args[0]'   # drop --user
verb=${args[1]:-}
svc=""
for a in "${args[@]:1}"; do case "$a" in zirkular-preview@*) svc=$a ;; esac; done
key=${svc#zirkular-preview@}; key=${key%.service}
envf="$HOME/.local/share/zirkular-previews/$key/unit.env"
port=""; [ -f "$envf" ] && port=$(sed -n 's/^ZIRKULAR_PORT=//p' "$envf")
case "$verb" in
  start|restart)
    [ -n "$port" ] && "$HOME/.local/share/zirkular-previews/$key/bin/zirkular" version >"$ZK_TEST_TMP/running/$port" ;;
  stop) [ -n "$port" ] && rm -f "$ZK_TEST_TMP/running/$port" ;;
  disable) [ -n "$port" ] && rm -f "$ZK_TEST_TMP/running/$port"; rm -f "$ZK_TEST_TMP/enabled-$key" ;;
  enable) touch "$ZK_TEST_TMP/enabled-$key" ;;
  is-active) [ -n "$port" ] && [ -f "$ZK_TEST_TMP/running/$port" ] && exit 0 || exit 3 ;;
esac
exit 0
EOF2
cat >"$HOME/bin/curl" <<'EOF2'
#!/usr/bin/env bash
port=""
for a in "$@"; do case "$a" in http://127.0.0.1:*/api/health) port=${a#http://127.0.0.1:}; port=${port%%/*} ;; esac; done
[ -n "$port" ] && [ -f "$ZK_TEST_TMP/running/$port" ] || exit 7
sha=$(cat "$ZK_TEST_TMP/running/$port")
[ -f "$ZK_TEST_TMP/unhealthy" ] && [ "$sha" = "$(cat "$ZK_TEST_TMP/unhealthy")" ] && exit 22
echo "{\"ok\":true,\"sha\":\"$sha\"}"
EOF2
cat >"$HOME/bin/ss" <<'EOF2'
#!/usr/bin/env bash
cat "$ZK_TEST_TMP/listening" 2>/dev/null || true
EOF2
cat >"$HOME/bin/gh" <<'EOF2'
#!/usr/bin/env bash
# Data: $ZK_TEST_TMP/gh/<n> = "<branch>\t<oid>\t<STATE>"; a file named "fail" makes every call fail.
d="$ZK_TEST_TMP/gh"
[ -f "$d/fail" ] && exit 1
case "$1 $2" in
  "pr view")
    f="$d/$3"; [ -f "$f" ] || exit 1
    case "$*" in
      *headRefName*) cat "$f" ;;
      *) cut -f3 "$f" ;;
    esac ;;
  "pr list")
    branch=$4; states=(); first=""
    for f in "$d"/[0-9]*; do
      [ -f "$f" ] || continue
      [ "$(cut -f1 "$f")" = "$branch" ] || continue
      st=$(cut -f3 "$f")
      case "$*" in
        *"--state open"*) [ "$st" = OPEN ] && { echo "$(basename "$f")"; exit 0; } ;;
        *) echo "$st" ;;
      esac
    done
    case "$*" in *"--state open"*) echo null ;; esac ;;
  *) exit 1 ;;
esac
EOF2
cat >"$tmp/fakebuild.sh" <<'EOF2'
#!/usr/bin/env bash
# Stands in for the web and cargo build: a stub "zirkular" whose version is the short HEAD sha.
sha=$(git rev-parse --short HEAD)
git status --porcelain --untracked-files=no | grep -q . && sha="$sha-dirty"
[ -f "$ZK_TEST_TMP/bad-build" ] && sha=bad
mkdir -p "$CARGO_TARGET_DIR/release"
init_cmd='mkdir -p "$ZIRKULAR_HOME"'
if [ -f "$ZK_TEST_TMP/bad-init" ]; then init_cmd='echo "table attachments already exists" >&2; exit 1'; fi
cat >"$CARGO_TARGET_DIR/release/zirkular" <<STUB
#!/usr/bin/env bash
case "\$1" in
  version) echo $sha ;;
  init) $init_cmd ;;
esac
STUB
chmod +x "$CARGO_TARGET_DIR/release/zirkular"
echo "$sha" >>"$ZK_TEST_TMP/builds.log"
EOF2
chmod +x "$HOME/bin/"* "$tmp/fakebuild.sh"
export ZK_PREVIEW_BUILD_CMD='"$ZK_TEST_TMP/fakebuild.sh"'

# Operator settings. The route commands only log.
export ZK_TEST_LOG="$tmp/routes.log"
cat >"$tmp/deploy.env" <<'EOF2'
ZK_PREVIEW_ROUTE_CMD='echo "route $name $port" >>"$ZK_TEST_LOG"'
ZK_PREVIEW_UNROUTE_CMD='echo "unroute $name" >>"$ZK_TEST_LOG"'
ZK_PREVIEW_URL_CMD='echo "https://$name.example.com"'
EOF2
: >"$tmp/empty.env"
export ZK_DEPLOY_ENV="$tmp/deploy.env"

# ---- repo and origin -----------------------------------------------------------------------
export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@example.test GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@example.test
git init -q --bare -b main "$tmp/origin.git"
git clone -q "$tmp/origin.git" "$tmp/repo" 2>/dev/null
repo="$tmp/repo"
mkdir -p "$repo/deploy"
cp "$real"/deploy/{preview.sh,preview-lib.sh,lib.sh,zirkular-preview@.service} "$repo/deploy/"
echo base >"$repo/app.txt"
git -C "$repo" add -A && git -C "$repo" commit -q -m base
git -C "$repo" push -q origin main 2>/dev/null
commit_on() { # branch, text: a new commit on a branch (created from main if needed)
  git -C "$repo" checkout -q -B "$1" "${3:-main}"
  echo "$2" >>"$repo/app.txt"
  git -C "$repo" commit -q -am "$2"
}
publish_pr() { # n, branch, STATE: expose the branch as pull/<n>/head and in the fake gh
  local oid; oid=$(git -C "$repo" rev-parse "$2")
  git -C "$repo" push -q -f origin "$oid:refs/pull/$1/head" 2>/dev/null
  printf '%s\t%s\t%s\n' "$2" "$oid" "$3" >"$tmp/gh/$1"
}
commit_on feature-a one
commit_on feat/Cool_Thing two
git -C "$repo" checkout -q main
publish_pr 7 feature-a OPEN
P="$repo/deploy/preview.sh"
run() { out=$("$@" 2>&1) && rc=0 || rc=$?; }

# ---- prod database -------------------------------------------------------------------------
prod="$HOME/.local/share/zirkular/zirkular.db"
mkdir -p "$(dirname "$prod")"
for f in "${migrations[@]}"; do sqlite3 "$prod" <"$f"; done
sqlite3 "$prod" <<'SQL'
INSERT INTO events (at, actor, kind, payload) VALUES (1, 'system', 'member.joined', '{}');
INSERT INTO members (id, kind, name, short, avatar, email, role, created_at)
VALUES ('m_agent', 'agent', 'Agent', 'Ag', 'a', NULL, NULL, 1),
       ('m_human', 'human', 'Human', 'Hu', 'b', 'human@example.test', 'Admin', 2);
INSERT INTO credentials (member_id, password_hash) VALUES ('m_human', 'prod-password-hash');
INSERT INTO tokens (secret_hash, member_id, created_at) VALUES ('prod-agent-token', 'm_agent', 1);
INSERT INTO sessions (secret_hash, member_id, created_at, expires_at) VALUES ('prod-session', 'm_human', 1, 9999999999999);
INSERT INTO codes (code_hash, kind, created_by, created_at, expires_at) VALUES ('prod-code', 'connect', 'm_human', 1, 9999999999999);
INSERT INTO devices (id, member_id, name, platform, secret_hash, created_at, last_used_at)
VALUES ('d_prod', 'm_human', 'Prod Phone', 'android', 'prod-device-token', 1, 1);
INSERT INTO push_subscriptions (id, member_id, endpoint, p256dh, auth, device_id, session_hash, created_at)
VALUES ('pd_prod', 'm_human', 'https://push.example.test/prod-phone', x'04', x'00', 'd_prod', NULL, 1);
SQL
# Attached files: bytes named by their hash, one stale temp file of an upload that never finished.
prod_files="$HOME/.local/share/zirkular/issue-files"
mkdir -p "$prod_files/ab"
printf 'attached bytes' >"$prod_files/ab/abcdef"
printf 'half an upload' >"$prod_files/.tmp-1234"
# The pictures and demos of requests live in a second folder, handled the same way.
prod_requests="$HOME/.local/share/zirkular/attachments"
mkdir -p "$prod_requests/cd"
printf 'request bytes' >"$prod_requests/cd/cdef01"
printf 'half a request upload' >"$prod_requests/.tmp-5678"
prod_sum() { { sqlite3 "$prod" .dump; find "$prod_files" "$prod_requests" -type f | sort | xargs sha256sum; } | sha256sum; }
prod_before=$(prod_sum)
pv="$HOME/.local/share/zirkular-previews"
data() { echo "$pv/$1/home/zirkular.db"; }

# 1. Create from a PR number.
run "$P" up 7
assert_eq "$rc" 0 "create from PR exit ($out)"
sha7=$(git -C "$repo" rev-parse --short feature-a)
assert_has "$out" "url:  https://zirkular-pr-7.example.com" "url printed"
assert_has "$out" "sha:  $sha7" "sha printed"
assert_has "$out" "port: 7800" "first port"
assert_eq "$(q "$(data pr-7)" "SELECT count(*) FROM members;")" 2 "members copied from prod"
assert_eq "$(q "$(data pr-7)" "SELECT count(*) FROM sessions;")|$(q "$(data pr-7)" "SELECT count(*) FROM tokens;")|$(q "$(data pr-7)" "SELECT count(*) FROM codes;")|$(q "$(data pr-7)" "SELECT count(*) FROM devices;")|$(q "$(data pr-7)" "SELECT count(*) FROM push_subscriptions;")" "0|0|0|0|0" "sessions, tokens, codes, devices, push subscriptions dropped"
assert_eq "$(q "$(data pr-7)" "SELECT password_hash FROM credentials;")" prod-password-hash "humans keep their password"
assert_eq "$(prod_sum)" "$prod_before" "prod database and files unchanged"
pv_files="$HOME/.local/share/zirkular-previews/pr-7/home/issue-files"
assert_eq "$(cat "$pv_files/ab/abcdef")" "attached bytes" "attached files copied from prod"
assert_eq "$(stat -c %h "$pv_files/ab/abcdef")" 1 "the preview has its own copy, not a link to prod's file"
[ ! -e "$pv_files/.tmp-1234" ] || fail "an unfinished upload was copied"
pv_requests="$HOME/.local/share/zirkular-previews/pr-7/home/attachments"
assert_eq "$(cat "$pv_requests/cd/cdef01")" "request bytes" "request attachments copied from prod"
assert_eq "$(stat -c %h "$pv_requests/cd/cdef01")" 1 "the preview has its own copy of the request attachment"
[ ! -e "$pv_requests/.tmp-5678" ] || fail "an unfinished request upload was copied"
assert_eq "$(cat "$tmp/routes.log")" "route zirkular-pr-7 7800" "route called with name and port"
assert_has "$(cat "$pv/pr-7/unit.env")" 'ZIRKULAR_PUBLIC_URL="https://zirkular-pr-7.example.com"' "public url handed to the unit"
assert_has "$(cat "$pv/pr-7/unit.env")" "ZIRKULAR_PORT=7800" "port handed to the unit"
[ -f "$HOME/.config/systemd/user/zirkular-preview@.service" ] || fail "unit template not installed"
[ -f "$tmp/enabled-pr-7" ] || fail "instance not enabled"
[ -f "$tmp/running/7800" ] || fail "instance not started"
assert_eq "$(git -C "$repo" rev-parse --abbrev-ref HEAD)" main "caller's checkout still on main"
assert_eq "$(git -C "$repo" status --porcelain)" "" "caller's checkout untouched"
[ -d "$pv/pr-7/src/.git" ] || [ -f "$pv/pr-7/src/.git" ] || fail "no build checkout under the instance"

# 2. Create from a branch name; its slug is the key; the port skips a listening one and another preview's.
echo "LISTEN 0 128 127.0.0.1:7801 0.0.0.0:*" >"$tmp/listening"
run "$P" up feat/Cool_Thing
assert_eq "$rc" 0 "create from branch exit ($out)"
assert_has "$out" "url:  https://zirkular-br-feat-cool-thing.example.com" "branch key"
assert_has "$out" "port: 7802" "port skips the listening 7801 and pr-7's 7800"
assert_has "$(cat "$tmp/routes.log")" "route zirkular-br-feat-cool-thing 7802" "route for the branch preview"
: >"$tmp/listening"

# 3. Redeploy keeps data, port and URL; an unchanged source is not rebuilt.
q "$(data pr-7)" "UPDATE members SET name='Edited on the preview' WHERE id='m_human';"
builds=$(wc -l <"$tmp/builds.log")
run "$P" up 7
assert_eq "$rc" 0 "redeploy unchanged exit ($out)"
assert_has "$out" "not rebuilding" "unchanged source skips the build"
assert_eq "$(wc -l <"$tmp/builds.log")" "$builds" "no build ran"
git -C "$repo" checkout -q feature-a && echo more >>"$repo/app.txt" && git -C "$repo" commit -q -am more && git -C "$repo" checkout -q main
publish_pr 7 feature-a OPEN
sha7b=$(git -C "$repo" rev-parse --short feature-a)
run "$P" up 7
assert_eq "$rc" 0 "redeploy exit ($out)"
assert_has "$out" "port: 7800" "same port"
assert_has "$out" "sha:  $sha7b" "new sha"
assert_has "$out" "url:  https://zirkular-pr-7.example.com" "same url"
assert_eq "$(q "$(data pr-7)" "SELECT name FROM members WHERE id='m_human';")" "Edited on the preview" "redeploy keeps the data"
assert_eq "$("$pv/pr-7/bin/zirkular.prev" version)" "$sha7" "previous binary kept"
assert_eq "$(grep -c '^route zirkular-pr-7 7800$' "$tmp/routes.log")" 3 "route called on every deploy"

# 4. --fresh recopies from prod, keeps the port.
mkdir -p "$pv_files/zz" && echo stray >"$pv_files/zz/zzzz"
mkdir -p "$pv_requests/zz" && echo stray >"$pv_requests/zz/zzzz"
run "$P" up --fresh 7
assert_eq "$rc" 0 "--fresh exit ($out)"
assert_has "$out" "port: 7800" "--fresh keeps the port"
assert_eq "$(q "$(data pr-7)" "SELECT name FROM members WHERE id='m_human';")" Human "--fresh recopied the data"
assert_eq "$(prod_sum)" "$prod_before" "prod database still unchanged"
assert_eq "$(cat "$pv_files/ab/abcdef")" "attached bytes" "--fresh copies the files again"
[ ! -e "$pv_files/zz" ] || fail "--fresh kept a file that prod does not have"
assert_eq "$(cat "$pv_requests/cd/cdef01")" "request bytes" "--fresh copies the request attachments again"
[ ! -e "$pv_requests/zz" ] || fail "--fresh kept a request attachment that prod does not have"

# 5. No argument builds the current checkout as it is, named after its open PR, else its branch.
git -C "$repo" checkout -q feature-a
echo "uncommitted" >>"$repo/app.txt"
run "$P" up
assert_eq "$rc" 0 "current checkout exit ($out)"
assert_has "$out" "preview pr-7 (branch feature-a)" "named after the open PR"
assert_has "$out" "sha:  $sha7b-dirty" "uncommitted changes are built"
assert_eq "$(git -C "$repo" status --porcelain)" " M app.txt" "the caller's changes are left alone"
git -C "$repo" checkout -q -- app.txt
git -C "$repo" checkout -q feat/Cool_Thing
run "$P" up
assert_eq "$rc" 0 "current checkout, no PR exit ($out)"
assert_has "$out" "preview br-feat-cool-thing" "named after the branch without a PR"
assert_has "$out" "port: 7802" "same instance, same port"
git -C "$repo" checkout -q main

# 6. The cap refuses a new instance, names what prune would drop, still allows a redeploy.
printf 'feature-a\t%s\tMERGED\n' "$(git -C "$repo" rev-parse feature-a)" >"$tmp/gh/7"
publish_pr 9 feat/Cool_Thing OPEN
run env ZK_PREVIEW_MAX=2 "$P" up 9
assert_eq "$rc" 1 "cap refuses (exit)"
assert_has "$out" "2 preview instances already exist (ZK_PREVIEW_MAX=2)" "cap message"
assert_has "$out" "would remove: pr-7" "cap names the merged preview"
[ ! -d "$pv/pr-9" ] || fail "refused instance left files behind"
run env ZK_PREVIEW_MAX=2 "$P" up 7
assert_eq "$rc" 0 "redeploy allowed at the cap ($out)"

# 7. previews lists every instance with its PR state; ? when gh fails.
run "$P" list
assert_eq "$rc" 0 "list exit"
assert_has "$out" "pr-7" "list has pr-7"
row=$(grep '^pr-7 ' <<<"$out")
for want in feature-a 7800 running merged https://zirkular-pr-7.example.com; do assert_has "$row" "$want" "pr-7 row"; done
row=$(grep '^br-feat-cool-thing ' <<<"$out")
assert_has "$row" open "branch whose PR is open"
rm "$tmp/gh/9"
run "$P" list
assert_has "$(grep '^br-feat-cool-thing ' <<<"$out")" none "branch without a PR"
touch "$tmp/gh/fail"
run "$P" list
assert_has "$(grep '^pr-7 ' <<<"$out")" " ? " "? when gh fails"
rm "$tmp/gh/fail"

# 8. Prune: merged and closed go, open, none and unknown stay. Dry run removes nothing.
publish_pr 8 feature-a CLOSED
publish_pr 10 feature-a OPEN
run "$P" up 8;  assert_eq "$rc" 0 "create pr-8 ($out)"
run "$P" up 10; assert_eq "$rc" 0 "create pr-10 ($out)"
publish_pr 11 feature-a OPEN
run "$P" up 11; assert_eq "$rc" 0 "create pr-11 ($out)"
rm "$tmp/gh/11"   # gh no longer knows it: state unknown, so it stays
run "$P" prune --dry-run
assert_eq "$rc" 0 "dry run exit"
assert_has "$out" "would remove pr-7" "dry run lists merged"
assert_has "$out" "would remove pr-8" "dry run lists closed"
for k in br-feat-cool-thing pr-10 pr-11; do assert_not_has "$out" "$k" "dry run keeps $k"; done
[ -d "$pv/pr-7" ] && [ -d "$pv/pr-8" ] || fail "dry run removed something"
: >"$tmp/routes.log"
run "$P" prune
assert_eq "$rc" 0 "prune exit"
[ ! -d "$pv/pr-7" ] && [ ! -d "$pv/pr-8" ] || fail "prune left merged or closed instances"
for k in br-feat-cool-thing pr-10 pr-11; do [ -d "$pv/$k" ] || fail "prune removed $k"; done
assert_eq "$(sort "$tmp/routes.log" | tr '\n' ' ')" "unroute zirkular-pr-7 unroute zirkular-pr-8 " "unroute called for the pruned"
[ ! -f "$tmp/running/7800" ] || fail "pruned instance still running"
[ ! -f "$tmp/enabled-pr-7" ] || fail "pruned instance still enabled"
assert_not_has "$(git -C "$repo" worktree list)" "zirkular-previews/pr-7" "pruned build checkout unregistered"
touch "$tmp/gh/fail"
run "$P" prune
assert_eq "$rc" 0 "prune with gh down never fails"
for k in br-feat-cool-thing pr-10 pr-11; do [ -d "$pv/$k" ] || fail "prune with gh down removed $k"; done
rm "$tmp/gh/fail"

# 9. preview-rm is idempotent and refuses what is not a preview.
run "$P" rm pr-10
assert_eq "$rc" 0 "rm exit ($out)"
[ ! -d "$pv/pr-10" ] || fail "rm left the instance"
run "$P" rm 10
assert_eq "$rc" 0 "second rm is not an error ($out)"
assert_has "$out" "nothing to remove" "second rm says so"
for k in prod pre test zirkular ../zirkular; do
  run "$P" rm "$k"
  assert_eq "$rc" 2 "rm $k refused"
  assert_has "$out" "is not a preview" "rm $k message"
done
[ -f "$prod" ] || fail "prod database gone"
run "$P" rm 11 pr-11
assert_eq "$rc" 0 "rm several keys ($out)"
assert_has "$(cat "$tmp/systemctl.log")" "disable --now zirkular-preview@pr-11.service" "rm disables and stops the unit"

# 10. A failed health check: a first deploy is removed, a redeploy rolls back.
touch "$tmp/bad-build"; echo bad >"$tmp/unhealthy"
publish_pr 12 feature-a OPEN
: >"$tmp/routes.log"
run "$P" up 12
assert_eq "$rc" 1 "failed first deploy exit"
assert_not_has "$out" "unbound variable" "failed first deploy has no unbound variable"
assert_has "$out" "did not become healthy with sha bad" "health failure reported"
assert_has "$out" "removing the half-made instance" "first deploy cleaned up"
[ ! -d "$pv/pr-12" ] || fail "half-made instance left files"
[ ! -f "$tmp/running/7800" ] || fail "half-made instance still running"
assert_eq "$(cat "$tmp/routes.log")" "route zirkular-pr-12 7800
unroute zirkular-pr-12" "route then unroute"
rm "$tmp/bad-build"
commit_on feat/Cool_Thing three; git -C "$repo" checkout -q main
good=$("$pv/br-feat-cool-thing/bin/zirkular" version)
touch "$tmp/bad-build"
run "$P" up feat/Cool_Thing
assert_eq "$rc" 1 "failed redeploy exit"
assert_not_has "$out" "unbound variable" "failed redeploy has no unbound variable"
assert_has "$out" "if the data was migrated by an older build of this branch, rerun with --fresh" "failed redeploy hints at --fresh"
assert_has "$out" "just preview --fresh feat/Cool_Thing" "failed redeploy names the exact command"
assert_has "$out" "ROLLED BACK" "rollback reported"
assert_eq "$("$pv/br-feat-cool-thing/bin/zirkular" version)" "$good" "previous binary is current again"
assert_eq "$(cat "$tmp/running/7802")" "$good" "previous binary is running again"
assert_eq "$(sed -n 's/^sha=//p' "$pv/br-feat-cool-thing/meta.env")" "$good" "meta keeps the sha that is running"
rm "$tmp/bad-build" "$tmp/unhealthy"

# 11. A failed init on a redeploy rolls back and hints at --fresh; a first deploy is removed.
commit_on feat/init-fail one
git -C "$repo" checkout -q main
publish_pr 13 feat/init-fail OPEN
run "$P" up 13
assert_eq "$rc" 0 "create pr-13 ($out)"
init_old=$(git -C "$repo" rev-parse --short feat/init-fail)
init_port=$(sed -n 's/^port=//p' "$pv/pr-13/meta.env")
q "$(data pr-13)" "UPDATE members SET name='Kept while init fails' WHERE id='m_human';"
commit_on feat/init-fail two
git -C "$repo" checkout -q main
publish_pr 13 feat/init-fail OPEN
init_new=$(git -C "$repo" rev-parse --short feat/init-fail)
touch "$tmp/bad-init"
run "$P" up 13
assert_eq "$rc" 1 "failed init redeploy exit"
assert_not_has "$out" "unbound variable" "failed init redeploy has no unbound variable"
assert_has "$out" "the data was migrated by an older build of this branch; rerun with --fresh" "failed init redeploy hints at --fresh"
assert_has "$out" "just preview --fresh 13" "failed init redeploy names the exact command"
assert_eq "$(grep -cF 'the data was migrated by an older build of this branch; rerun with --fresh' <<<"$out")" 1 "hint printed once"
assert_eq "$("$pv/pr-13/bin/zirkular" version)" "$init_old" "failed init redeploy restores the previous binary"
assert_eq "$(cat "$tmp/running/$init_port")" "$init_old" "failed init redeploy runs the previous sha"
assert_eq "$(sed -n 's/^sha=//p' "$pv/pr-13/meta.env")" "$init_old" "failed init redeploy keeps meta sha"
assert_eq "$(q "$(data pr-13)" "SELECT name FROM members WHERE id='m_human';")" "Kept while init fails" "failed init redeploy keeps the data"
assert_eq "$("$pv/pr-13/bin/zirkular.prev" version)" "$init_new" "failed build kept as prev"
touch "$tmp/bad-init"
publish_pr 14 feature-a OPEN
run "$P" up 14
assert_eq "$rc" 1 "failed init first deploy exit"
assert_not_has "$out" "unbound variable" "failed init first deploy has no unbound variable"
assert_has "$out" "removing the half-made instance" "failed init first deploy cleaned up"
[ ! -d "$pv/pr-14" ] || fail "half-made instance left files after failed init"
rm "$tmp/bad-init"

# 12. Without route settings the instance is on its port only.
export ZK_DEPLOY_ENV="$tmp/empty.env"
: >"$tmp/routes.log"
run "$P" up 7
assert_eq "$rc" 0 "no route settings ($out)"
assert_has "$out" "url:  http://127.0.0.1:" "local url without settings"
assert_eq "$(cat "$tmp/routes.log")" "" "no route command ran"

# The prod database was never written.
assert_eq "$(prod_sum)" "$prod_before" "prod database unchanged at the end"
echo "preview tests: ok"
