#!/usr/bin/env bash
# Isolated test for the ship lock (deploy/ship.sh, rollback.sh, lib.sh): fake HOME, a temp repo
# with a bare origin holding copies of the real scripts, and stubs for everything that would touch
# the host. Guards are on. Never touches this host, its services or the real lock.
#   deploy/test_ship.sh [case...]     (default: every case)
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
# This test runs inside `just verify`, inside a real ship that holds the real lock.
unset ZK_SHIP_LOCK ZK_SHIP_TARGET ZK_SHIP_SKIP_GUARDS ZK_DEPLOY_ENV ZK_TEST_HOME
unset ZK_ROUTE_CMD ZK_HEALTH_WAIT ZK_EXPECT_SHA
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE XDG_CONFIG_HOME
real_git="$(command -v git)"
tmp="$(mktemp -d)"
export HOME="$tmp/home" ZK_T="$tmp" REAL_GIT="$real_git"
export PATH="$tmp/stubs:$PATH"
lock="$HOME/.local/share/zirkular-ship.lock"
target_port=7792
WAIT_TICKS=600 # of 50 ms each: every wait fails after about 30 s instead of hanging

spawned=()
cleanup() {
  local rc=$? pid
  touch "$tmp/open-all"
  for pid in "${spawned[@]:-}"; do [ -z "$pid" ] || kill "$pid" 2>/dev/null || true; done
  if [ -f "$tmp/lingering" ]; then
    while read -r pid; do kill "$pid" 2>/dev/null || true; done <"$tmp/lingering"
  fi
  wait 2>/dev/null || true
  rm -rf "${tmp:?}"
  return "$rc"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  local f
  for f in "$tmp"/out.* "$tmp/events"; do
    [ -f "$f" ] && { echo "--- ${f##*/}"; cat "$f"; } >&2
  done
  exit 1
}
assert_eq() { [ "$1" = "$2" ] || fail "$3: expected [$2], got [$1]"; }
assert_has() { grep -qF -- "$2" "$1" || fail "$3: [$2] not in ${1##*/}"; }
assert_lacks() { ! grep -qF -- "$2" "$1" || fail "$3: [$2] in ${1##*/}"; }

wait_for() { # wait_for <what> <command...>
  local what=$1 i
  shift
  for ((i = 0; i < WAIT_TICKS; i++)); do
    "$@" >/dev/null 2>&1 && return 0
    sleep 0.05
  done
  fail "timed out waiting for $what"
}
gone() { ! kill -0 "$1" 2>/dev/null; }
lock_free() { flock -n "$lock" true; }

# ---- stubs ----------------------------------------------------------------------------------
mkdir -p "$(dirname "$lock")" "$tmp/stubs"
printf '[user]\n\tname = Test\n\temail = test@example.test\n[init]\n\tdefaultBranch = main\n' >"$HOME/.gitconfig"

stub() { # stub <path>, body on stdin
  cat >"$1"
  chmod +x "$1"
}

# Shared by the stubs: log an event; hold at a gate until the test opens it; leave a child behind,
# as a leaked test server or a cache daemon would.
stub "$tmp/stubs/stub-lib" <<'EOF'
#!/usr/bin/env bash
event() { echo "$* ${SHIP_ID:-0}" >>"$ZK_T/events"; }
hold() { # hold <name>: only when the test armed $ZK_T/gate.<name>
  [ -e "$ZK_T/gate.$1" ] || return 0
  echo "$$" >"$ZK_T/at.$1.new" && mv "$ZK_T/at.$1.new" "$ZK_T/at.$1"
  local i
  for ((i = 0; i < 2400; i++)); do
    [ -d "$ZK_T" ] || exit 1 # the test is over
    { [ -e "$ZK_T/open.$1" ] || [ -e "$ZK_T/open-all" ]; } && return 0
    sleep 0.05
  done
  echo "stub: nobody opened gate $1" >&2
  exit 1
}
linger() {
  [ -e "$ZK_T/linger" ] || return 0
  sleep 120 >/dev/null 2>&1 </dev/null &
  echo "$!" >>"$ZK_T/lingering"
}
EOF

stub "$tmp/stubs/just" <<'EOF'
#!/usr/bin/env bash
. stub-lib
event "$1"
linger
hold "$1.${SHIP_ID:-0}"
EOF

# The target answers /api/health once something was deployed to it.
stub "$tmp/stubs/curl" <<'EOF'
#!/usr/bin/env bash
url="${*: -1}"
port="${url#http://127.0.0.1:}"
port="${port%%/*}"
[ -f "$ZK_T/running.$port" ] || exit 7
echo "{\"ok\":true,\"sha\":\"$(cat "$ZK_T/running.$port")\",\"schema\":1}"
EOF

stub "$tmp/stubs/systemctl" <<'EOF'
#!/usr/bin/env bash
. stub-lib
bin="$HOME/.local/share/zirkular-test/bin/zirkular"
case "$*" in
  *"restart zirkular-test.service")
    hold "restart"
    "$bin" version >"$ZK_T/running.7792"
    ;;
esac
EOF

# Daemons git itself may start (fsmonitor, background maintenance) on status and fetch.
stub "$tmp/stubs/git" <<'EOF'
#!/usr/bin/env bash
. stub-lib
case "${1:-}" in status | fetch) linger ;; esac
exec "$REAL_GIT" "$@"
EOF

# ---- the repo ship runs from ----------------------------------------------------------------
git init -q --bare "$tmp/origin.git"
git clone -q "$tmp/origin.git" "$tmp/a" 2>/dev/null
mkdir -p "$tmp/a/deploy"
cp "$root/deploy/ship.sh" "$root/deploy/lib.sh" "$root/deploy/rollback.sh" "$tmp/a/deploy/"

stub "$tmp/a/deploy/pre-reset.sh" <<'EOF'
#!/usr/bin/env bash
. stub-lib
event pre-reset
EOF
stub "$tmp/a/deploy/deploy.sh" <<'EOF'
#!/usr/bin/env bash
. stub-lib
event "deploy-$1"
hold "deploy-$1.${SHIP_ID:-0}"
sha=$(git rev-parse --short HEAD)
if [ "$1" = test ] && [ ! -e "$ZK_T/no-health" ]; then echo "$sha" >"$ZK_T/running.7792"; fi
event "deployed-$1"
echo "DEPLOY_RESULT env=$1 sha=$sha backup=none"
EOF
stub "$tmp/a/deploy/preview.sh" <<'EOF'
#!/usr/bin/env bash
. stub-lib
event prune
linger
EOF
git -C "$tmp/a" add -A
git -C "$tmp/a" commit -qm one
git -C "$tmp/a" push -q origin HEAD:main
git clone -q "$tmp/origin.git" "$tmp/b"

# ---- helpers --------------------------------------------------------------------------------
reset() {
  rm -f "$tmp"/out.* "$tmp"/gate.* "$tmp"/at.* "$tmp"/open.* "$tmp"/running.* "$tmp/no-health" "$tmp/linger"
  : >"$tmp/events"
  git -C "$tmp/a" pull -q origin main
  git -C "$tmp/b" pull -q origin main
  wait_for "the lock of the previous case to be free" lock_free
}
gate() { touch "$tmp/gate.$1"; }
open_gate() { touch "$tmp/open.$1"; }
at_gate() { wait_for "a stub to reach gate $1" test -e "$tmp/at.$1"; }

pid_of=()
ship() { # ship <id> <checkout>: in the background, output in $tmp/out.<id>
  SHIP_ID=$1 ZK_SHIP_TARGET=test "$tmp/$2/deploy/ship.sh" >"$tmp/out.$1" 2>&1 &
  pid_of[$1]=$!
  spawned+=("$!")
}
status=0
ended() { # ended <id>: wait for that ship and set $status
  wait_for "ship $1 to exit" gone "${pid_of[$1]}"
  status=0
  wait "${pid_of[$1]}" || status=$?
}
succeeded() { ended "$1"; assert_eq "$status" 0 "exit status of ship $1"; }
waiting() { wait_for "ship $1 to say it waits for the lock" grep -q "waiting for the ship lock" "$tmp/out.$1"; }
count() { grep -c "^$1 " "$tmp/events" || true; }
sha_of() { git -C "$tmp/$1" rev-parse --short HEAD; }

# ---- cases ----------------------------------------------------------------------------------

case_second_ship_waits() {
  reset
  echo 0000000 >"$tmp/running.$target_port" # the target runs another sha: ship as usual
  gate verify.1
  ship 1 a
  at_gate verify.1
  ship 2 a
  waiting 2
  assert_has "$tmp/out.2" "pid ${pid_of[1]}," "the wait names the holder's pid"
  assert_has "$tmp/out.2" "sha $(sha_of a)," "and its sha"
  grep -qE 'held by ship \(.*started [0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:]{8}Z\)' "$tmp/out.2" \
    || fail "and when it started"
  assert_eq "$(count verify)" 1 "the second ship does not verify while the first runs"
  open_gate verify.1
  succeeded 1
  succeeded 2
  assert_has "$tmp/out.2" "test already runs $(sha_of a)" "the second ship says there is nothing to do"
  assert_eq "$(count verify)" 1 "one verify"
  assert_eq "$(count pre-reset)" 1 "one rehearsal reset"
  assert_eq "$(count deploy-pre)" 1 "one rehearsal deploy"
  assert_eq "$(count deploy-test)" 1 "one deploy"
}

case_origin_moves_while_waiting() {
  reset
  gate verify.1
  ship 1 a
  at_gate verify.1
  ship 2 a
  waiting 2
  git -C "$tmp/b" commit -q --allow-empty -m moved
  git -C "$tmp/b" push -q origin HEAD:main
  open_gate verify.1
  succeeded 1
  ended 2
  assert_eq "$status" 1 "the second ship refuses"
  assert_has "$tmp/out.2" "is not origin/main" "because origin/main moved during the wait"
  assert_eq "$(count deploy-test)" 1 "only the first ship deployed"
}

case_checkouts_serialize() {
  reset
  touch "$tmp/no-health" # the target never answers: both ships go all the way
  gate deploy-test.1
  ship 1 a
  at_gate deploy-test.1
  ship 2 b
  waiting 2
  assert_eq "$(count verify)" 1 "the other checkout has not started"
  open_gate deploy-test.1
  succeeded 1
  succeeded 2
  assert_eq "$(awk '{printf "%s", $NF}' "$tmp/events")" 1111111122222222 "one whole ship, then the other"
}

case_dirty_tree_is_not_called_shipped() {
  reset
  sha_of a >"$tmp/running.$target_port"
  touch "$tmp/a/untracked"
  SHIP_ID=1 ZK_SHIP_TARGET=test ZK_SHIP_SKIP_GUARDS=1 "$tmp/a/deploy/ship.sh" >"$tmp/out.1" 2>&1 \
    || fail "a rehearsal of a dirty tree runs"
  rm "$tmp/a/untracked"
  assert_eq "$(count deploy-test)" 1 "a dirty tree deploys although HEAD's sha is running"
}

case_killed_ship_releases_the_lock() {
  reset
  touch "$tmp/linger" # verify leaves a child behind
  gate verify.1
  ship 1 a
  at_gate verify.1
  rm "$tmp/linger"
  local child
  child=$(tail -n1 "$tmp/lingering")
  kill "${pid_of[1]}"
  ended 1
  kill -0 "$child" || fail "the child of verify should still be alive"
  ship 2 a
  succeeded 2
  assert_lacks "$tmp/out.2" "waiting for the ship lock" "the next ship does not wait"
  open_gate verify.1
  wait_for "the orphaned verify to exit" gone "$(cat "$tmp/at.verify.1")"
}

case_nothing_left_behind_keeps_the_lock() {
  reset
  touch "$tmp/linger" # git, verify, build and prune each leave a child behind
  ship 1 a
  succeeded 1
  rm "$tmp/linger"
  lock_free || fail "a child that outlived the ship keeps the lock: $(fuser -v "$lock" 2>&1 || true)"
}

# The real deploy.sh, on a copy, against the fake HOME and stubs: what ZK_ROUTE_CMD starts must
# not keep the lock it inherited.
case_route_command_does_not_keep_the_lock() {
  reset
  local repo="$tmp/route"
  mkdir -p "$repo/deploy" "$repo/target/release"
  cp "$root/deploy/deploy.sh" "$root/deploy/lib.sh" "$root/deploy/zirkular-pre.service" "$repo/deploy/"
  printf '#!/usr/bin/env bash\n[ "$1" != version ] || echo r0ute\n' >"$repo/target/release/zirkular"
  chmod +x "$repo/target/release/zirkular"
  echo r0ute >"$tmp/running.7791"
  touch "$tmp/linger"
  (
    exec 8>>"$lock"
    flock -n 8
    ZK_ROUTE_CMD='. stub-lib; linger; ( sleep 120 >/dev/null 2>&1 </dev/null & echo $! >>"$ZK_T/lingering" )' \
      "$repo/deploy/deploy.sh" pre
  ) >"$tmp/out.1" 2>&1 || fail "deploy.sh pre against the stubs"
  rm "$tmp/linger"
  lock_free || fail "what the route command started keeps the lock: $(fuser -v "$lock" 2>&1 || true)"
}

case_orphaned_deploy_keeps_the_lock() {
  reset
  gate deploy-test.1
  ship 1 a
  at_gate deploy-test.1
  kill "${pid_of[1]}"
  ended 1
  ship 2 a
  waiting 2
  assert_eq "$(count verify)" 1 "nothing starts while the orphaned deploy runs"
  open_gate deploy-test.1
  succeeded 2
}

roll() { code=0; "$tmp/a/deploy/rollback.sh" test >"$tmp/out.rollback" 2>&1 || code=$?; }

installed() { # installed <current sha> <previous sha>
  local dir="$HOME/.local/share/zirkular-test/bin"
  mkdir -p "$dir"
  printf '#!/usr/bin/env bash\necho %s\n' "$1" | stub "$dir/zirkular"
  printf '#!/usr/bin/env bash\necho %s\n' "$2" | stub "$dir/zirkular.prev"
}

case_rollback_refuses_while_shipping() {
  reset
  installed new1 old1
  gate verify.1
  ship 1 a
  at_gate verify.1
  roll
  assert_eq "$code" 1 "rollback refuses at once"
  assert_has "$tmp/out.rollback" "rollback refused" "and says so"
  assert_has "$tmp/out.rollback" "ship (pid ${pid_of[1]}, sha $(sha_of a)," "naming the holder"
  assert_has "$tmp/out.rollback" "kill ${pid_of[1]}" "and how to stop it"
  assert_eq "$("$HOME/.local/share/zirkular-test/bin/zirkular" version)" new1 "nothing changed"
  open_gate verify.1
  succeeded 1
  roll
  assert_eq "$code" 0 "rollback works afterwards"
  assert_has "$tmp/out.rollback" "rolled back test: sha old1" "and reports the sha"
}

case_ship_waits_for_a_rollback() {
  reset
  installed new1 old1
  gate restart
  "$tmp/a/deploy/rollback.sh" test >"$tmp/out.rollback" 2>&1 &
  local rollback=$!
  spawned+=("$rollback")
  at_gate restart
  ship 1 a
  waiting 1
  assert_has "$tmp/out.1" "held by rollback (pid $rollback," "the ship names the rollback"
  open_gate restart
  wait_for "the rollback to exit" gone "$rollback"
  wait "$rollback" || fail "the rollback succeeds"
  succeeded 1
}

cases=("$@")
[ "${#cases[@]}" -gt 0 ] || cases=(
  second_ship_waits
  origin_moves_while_waiting
  checkouts_serialize
  dirty_tree_is_not_called_shipped
  killed_ship_releases_the_lock
  nothing_left_behind_keeps_the_lock
  route_command_does_not_keep_the_lock
  orphaned_deploy_keeps_the_lock
  rollback_refuses_while_shipping
  ship_waits_for_a_rollback
)
for c in "${cases[@]}"; do "case_$c"; done
echo "ship tests: ok"
