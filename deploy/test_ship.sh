#!/usr/bin/env bash
# Isolated test for the ship lock (deploy/ship.sh, rollback.sh, pre.sh, lib.sh): fake HOME, a temp
# repo with a bare origin holding copies of the real scripts and justfile, and stubs for everything
# that would touch the host. Guards are on. Never touches this host, its services or the real lock.
#   deploy/test_ship.sh [case...]     (default: every case)
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
# Nothing of the caller's: a real ship lock, target or CI wait must not reach the scripts under test.
unset ZK_CI_WAIT ZK_CI_APPEAR_WAIT ZK_CI_POLL
unset ZK_SHIP_LOCK ZK_SHIP_TARGET ZK_SHIP_SKIP_GUARDS ZK_DEPLOY_ENV ZK_TEST_HOME
unset ZK_ROUTE_CMD ZK_HEALTH_WAIT ZK_EXPECT_SHA ZK_SKIP_DEPLOY_ENV
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE XDG_CONFIG_HOME
real_git="$(command -v git)"
# `just` is stubbed below; the real one runs the recipes of the test repo's copy of the justfile.
real_just="$(command -v just)" || { echo "test_ship.sh needs just" >&2; exit 1; }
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
  # A script under a recipe is not a child of this shell: stop whatever still has the fake lock open.
  [ ! -e "$lock" ] || fuser -k "$lock" >/dev/null 2>&1 || true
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
[ -z "${ZK_FROM_DEPLOY_ENV:-}" ] || event "deploy-env-reached-$1"
linger
hold "$1.${SHIP_ID:-0}"
EOF

# The `build` recipe itself, for when the justfile runs it and not the stub above.
stub "$tmp/stubs/npm" <<'EOF'
#!/usr/bin/env bash
EOF
stub "$tmp/stubs/cargo" <<'EOF'
#!/usr/bin/env bash
. stub-lib
event build
hold "build.${SHIP_ID:-0}"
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

# GitHub: the `verify` runs of a commit are the lines of $ZK_T/ci/<sha>, else of $ZK_T/ci/default,
# each "<status> <conclusion> <url>". With $ZK_T/gh-fails it cannot answer, and neither for a commit
# whose line is "unanswered". The pull requests of a commit are $ZK_T/pulls/<sha>, as the API gives
# them; with $ZK_T/gh-api-fails that one question gets no answer.
stub "$tmp/stubs/gh" <<'EOF'
#!/usr/bin/env bash
. stub-lib
if [[ "$1 $2" == "api repos/{owner}/{repo}/commits/"*/pulls && "$3" == --jq ]]; then
  linger
  [ ! -e "$ZK_T/gh-api-fails" ] || { echo "gh: HTTP 502" >&2; exit 1; }
  sha=${2%/pulls}
  pulls="$ZK_T/pulls/${sha##*/}"
  [ -f "$pulls" ] || pulls="$ZK_T/pulls/none"
  exec jq -r "$4" "$pulls"
fi
[[ "$*" == "run list --workflow ci.yml --commit "* ]] || { echo "gh stub: unexpected: $*" >&2; exit 2; }
echo "$6" >>"$ZK_T/gh.calls"
linger
[ ! -e "$ZK_T/gh-fails" ] || { echo "gh: HTTP 502" >&2; exit 1; }
runs="$ZK_T/ci/$6"
[ -f "$runs" ] || runs="$ZK_T/ci/default"
[ "$(cat "$runs")" != unanswered ] || { echo "gh: HTTP 502" >&2; exit 1; }
cat "$runs"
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
mkdir -p "$tmp/a/deploy" "$tmp/a/web"
touch "$tmp/a/web/.keep" # the `build` recipe starts with `cd web`
cp "$root/justfile" "$tmp/a/"
cp "$root/deploy/ship.sh" "$root/deploy/ci-gate.sh" "$root/deploy/lib.sh" "$root/deploy/rollback.sh" "$root/deploy/pre.sh" \
  "$tmp/a/deploy/"

stub "$tmp/a/deploy/pre-reset.sh" <<'EOF'
#!/usr/bin/env bash
. stub-lib
[ -z "${ZK_SKIP_DEPLOY_ENV:-}" ] || event deploy-env-skipped
event pre-reset
hold "pre-reset.${SHIP_ID:-0}"
EOF
stub "$tmp/a/deploy/deploy.sh" <<'EOF'
#!/usr/bin/env bash
. stub-lib
[ -z "${ZK_SKIP_DEPLOY_ENV:-}" ] || event deploy-env-skipped
event "deploy-$1"
hold "deploy-$1.${SHIP_ID:-0}"
sha=$(git rev-parse --short=8 HEAD)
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
  rm -rf "$tmp/ci" "$tmp/gh.calls" "$tmp/gh-fails" "$tmp/gh-api-fails" "$tmp/pulls"
  mkdir "$tmp/ci" "$tmp/pulls"
  echo '[]' >"$tmp/pulls/none"
  ci default "completed success https://ci/green"
  export ZK_CI_POLL=0.05 ZK_CI_APPEAR_WAIT=0
  unset ZK_CI_WAIT
  rm -f "$HOME/.config/zirkular/deploy.env"
  : >"$tmp/events"
  git -C "$tmp/a" pull -q origin main
  git -C "$tmp/b" pull -q origin main
  wait_for "the lock of the previous case to be free" lock_free
}
ci() { # ci <sha|default> [run...]: the verify runs GitHub has for it, none without a run
  local sha=$1
  shift
  { [ "$#" -eq 0 ] || printf '%s\n' "$@"; } >"$tmp/ci/$sha.new"
  mv "$tmp/ci/$sha.new" "$tmp/ci/$sha"
}
full_sha() { git -C "$tmp/$1" rev-parse HEAD; }
commit_to_main() { # commit_to_main <path...>: one commit that changes them, pushed, pulled into a
  local path
  for path in "$@"; do
    mkdir -p "$(dirname "$tmp/b/$path")"
    echo "$RANDOM$RANDOM" >>"$tmp/b/$path"
    git -C "$tmp/b" add -- "$path"
  done
  git -C "$tmp/b" commit -qm "change $*"
  git -C "$tmp/b" push -q origin HEAD:main
  git -C "$tmp/a" pull -q origin main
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
recipe() { # recipe <id> <name>: `just <name>` in checkout a, in the background like ship
  SHIP_ID=$1 "$real_just" --justfile "$tmp/a/justfile" --working-directory "$tmp/a" "$2" \
    >"$tmp/out.$1" 2>&1 &
  pid_of[$1]=$!
  spawned+=("$!")
}
status=0
ended() { # ended <id>: wait for that ship or recipe and set $status
  wait_for "run $1 to exit" gone "${pid_of[$1]}"
  status=0
  wait "${pid_of[$1]}" || status=$?
}
succeeded() { ended "$1"; assert_eq "$status" 0 "exit status of run $1"; }
waiting() { wait_for "ship $1 to say it waits for the lock" grep -q "waiting for the ship lock" "$tmp/out.$1"; }
count() { grep -c "^$1 " "$tmp/events" || true; }
sha_of() { git -C "$tmp/$1" rev-parse --short HEAD; }
built_sha_of() { git -C "$tmp/$1" rev-parse --short=8 HEAD; } # as a binary says it
holder_pid() { # holder_pid <recipe>: the pid the lock names for it
  grep -s "^$1 (pid " "$lock.info" | sed 's/.*(pid \([0-9]*\),.*/\1/' | grep . \
    || fail "$1 did not take the ship lock"
}
events_of() { awk -v id="$1" '$NF == id { printf "%s%s", sep, $1; sep = " " }' "$tmp/events"; }

# ---- cases ----------------------------------------------------------------------------------

case_second_ship_waits() {
  reset
  echo 0000000 >"$tmp/running.$target_port" # the target runs another sha: ship as usual
  gate build.1
  ship 1 a
  at_gate build.1
  ship 2 a
  waiting 2
  assert_has "$tmp/out.2" "pid ${pid_of[1]}," "the wait names the holder's pid"
  assert_has "$tmp/out.2" "sha $(sha_of a)," "and its sha"
  grep -qE 'held by ship \(.*started [0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:]{8}Z\)' "$tmp/out.2" \
    || fail "and when it started"
  assert_eq "$(count build)" 1 "the second ship does not build while the first runs"
  open_gate build.1
  succeeded 1
  succeeded 2
  assert_has "$tmp/out.2" "test already runs $(built_sha_of a)" "the second ship says there is nothing to do"
  assert_eq "$(count build)" 1 "one build"
  assert_eq "$(count pre-reset)" 1 "one rehearsal reset"
  assert_eq "$(count deploy-pre)" 1 "one rehearsal deploy"
  assert_eq "$(count deploy-test)" 1 "one deploy"
}

case_origin_moves_while_waiting() {
  reset
  gate build.1
  ship 1 a
  at_gate build.1
  ship 2 a
  waiting 2
  git -C "$tmp/b" commit -q --allow-empty -m moved
  git -C "$tmp/b" push -q origin HEAD:main
  open_gate build.1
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
  assert_eq "$(count build)" 1 "the other checkout has not started"
  open_gate deploy-test.1
  succeeded 1
  succeeded 2
  assert_eq "$(awk '{printf "%s", $NF}' "$tmp/events")" 11111112222222 "one whole ship, then the other"
}

case_dirty_tree_is_not_called_shipped() {
  reset
  built_sha_of a >"$tmp/running.$target_port"
  touch "$tmp/a/untracked"
  ci default "completed failure https://ci/red"
  SHIP_ID=1 ZK_SHIP_TARGET=test ZK_SHIP_SKIP_GUARDS=1 "$tmp/a/deploy/ship.sh" >"$tmp/out.1" 2>&1 \
    || fail "a rehearsal of a dirty tree runs"
  [ ! -e "$tmp/gh.calls" ] || fail "a rehearsal without guards does not ask CI"
  rm "$tmp/a/untracked"
  assert_eq "$(count deploy-test)" 1 "a dirty tree deploys although HEAD's sha is running"
}

case_killed_ship_releases_the_lock() {
  reset
  touch "$tmp/linger" # the CI check and the build leave children behind
  gate build.1
  ship 1 a
  at_gate build.1
  rm "$tmp/linger"
  local child
  child=$(tail -n1 "$tmp/lingering")
  kill "${pid_of[1]}"
  ended 1
  kill -0 "$child" || fail "the child of the build should still be alive"
  ship 2 a
  succeeded 2
  assert_lacks "$tmp/out.2" "waiting for the ship lock" "the next ship does not wait"
  open_gate build.1
  wait_for "the orphaned build to exit" gone "$(cat "$tmp/at.build.1")"
}

case_nothing_left_behind_keeps_the_lock() {
  reset
  touch "$tmp/linger" # git, gh, build and prune each leave a child behind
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
  assert_eq "$(count build)" 1 "nothing starts while the orphaned deploy runs"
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
  gate build.1
  ship 1 a
  at_gate build.1
  roll
  assert_eq "$code" 1 "rollback refuses at once"
  assert_has "$tmp/out.rollback" "rollback refused" "and says so"
  assert_has "$tmp/out.rollback" "ship (pid ${pid_of[1]}, sha $(sha_of a)," "naming the holder"
  assert_has "$tmp/out.rollback" "kill ${pid_of[1]}" "and how to stop it"
  assert_eq "$("$HOME/.local/share/zirkular-test/bin/zirkular" version)" new1 "nothing changed"
  open_gate build.1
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

case_pre_recipes_refuse_while_shipping() {
  reset
  gate build.1
  ship 1 a
  at_gate build.1
  local name id=2
  for name in deploy-pre pre-reset; do
    recipe "$id" "$name"
    ended "$id"
    assert_eq "$status" 1 "$name refuses at once"
    assert_has "$tmp/out.$id" "$name refused, nothing changed" "and says which command"
    assert_has "$tmp/out.$id" "ship (pid ${pid_of[1]}, sha $(sha_of a)," "naming the holder"
    assert_has "$tmp/out.$id" "kill ${pid_of[1]}" "and how to stop it"
    assert_has "$tmp/out.$id" "run \`just $name\` again" "and what to run then"
    assert_lacks "$tmp/out.$id" "rollback" "without speaking of another command"
    assert_eq "$(events_of "$id")" "" "$name builds, deploys and resets nothing"
    id=$((id + 1))
  done
  open_gate build.1
  succeeded 1
  recipe 4 deploy-pre
  succeeded 4
  assert_eq "$(events_of 4)" "build deploy-pre deployed-pre" "with the lock free it builds, then deploys"
  recipe 5 pre-reset
  succeeded 5
  assert_eq "$(events_of 5)" "pre-reset" "with the lock free it resets"
}

# While a `deploy-pre` builds or a `pre-reset` resets: a rollback refuses, a ship waits.
holds_off_rollback_and_ship() { # holds_off_rollback_and_ship <recipe> <gate> <its events>
  local name=$1 at=$2 events=$3 holder
  reset
  installed new1 old1
  gate "$at"
  recipe 1 "$name"
  at_gate "$at"
  holder=$(holder_pid "$name")
  roll
  assert_eq "$code" 1 "rollback refuses during $name"
  assert_has "$tmp/out.rollback" "rollback refused" "and says so"
  assert_has "$tmp/out.rollback" "$name (pid $holder, sha $(sha_of a)," "naming the holder"
  assert_has "$tmp/out.rollback" "run \`just rollback\` again" "and what to run then"
  ship 2 a
  waiting 2
  assert_has "$tmp/out.2" "held by $name (pid $holder," "the ship names the $name"
  assert_eq "$(events_of 2)" "" "and does nothing yet"
  open_gate "$at"
  succeeded 1
  succeeded 2
  assert_eq "$(events_of 1)" "$events" "$name finished"
  assert_eq "$(awk '{printf "%s", $NF}' "$tmp/events" | tr -s 12)" 12 "the whole $name, then the ship"
}

case_ship_waits_for_a_deploy_pre() {
  holds_off_rollback_and_ship deploy-pre build.1 "build deploy-pre deployed-pre"
}

case_ship_waits_for_a_pre_reset() {
  holds_off_rollback_and_ship pre-reset pre-reset.1 "pre-reset"
}

case_build_child_does_not_keep_the_lock() {
  reset
  touch "$tmp/linger" # the build leaves a child behind
  recipe 1 deploy-pre
  succeeded 1
  rm "$tmp/linger"
  lock_free || fail "a child of the build keeps the lock: $(fuser -v "$lock" 2>&1 || true)"
}

# The script is killed, its deploy or reset lives on: that still changes pre, so a ship waits.
orphan_keeps_the_lock() { # orphan_keeps_the_lock <recipe> <gate>
  reset
  gate "$2"
  recipe 1 "$1"
  at_gate "$2"
  local holder
  holder=$(holder_pid "$1")
  kill "$holder"
  ended 1
  ship 2 a
  waiting 2
  assert_eq "$(events_of 2)" "" "nothing starts while the orphan of $1 runs"
  open_gate "$2"
  succeeded 2
}

case_orphaned_deploy_pre_keeps_the_lock() { orphan_keeps_the_lock deploy-pre deploy-pre.1; }

case_orphaned_pre_reset_keeps_the_lock() { orphan_keeps_the_lock pre-reset pre-reset.1; }

# An `export` in deploy.env is for the route commands, not for the build.
case_deploy_env_does_not_reach_the_build() {
  reset
  mkdir -p "$HOME/.config/zirkular"
  echo 'export ZK_FROM_DEPLOY_ENV=1' >"$HOME/.config/zirkular/deploy.env"
  recipe 1 deploy-pre
  succeeded 1
  assert_eq "$(events_of 1)" "build deploy-pre deployed-pre" \
    "nothing from deploy.env in the build, and deploy.sh is left to read the file itself"
}

# ---- the CI gate ----------------------------------------------------------------------------

refused() { # refused <what the message says>: one ship that must build and deploy nothing
  ship 1 a
  ended 1
  assert_eq "$status" 1 "exit status of the refused ship"
  assert_has "$tmp/out.1" "ship refused: " "it says it refused"
  assert_has "$tmp/out.1" "$1" "and why"
  assert_eq "$(events_of 1)" "" "nothing built, reset or deployed"
  lock_free || fail "a refused ship keeps the lock"
}

shipped() {
  ship 1 a
  succeeded 1
  assert_eq "$(count deploy-test)" 1 "deployed"
}

waiting_for_ci() { wait_for "ship 1 to say it waits for CI" grep -q "waiting for CI" "$tmp/out.1"; }

case_ci_green_ships_without_running_the_tests() {
  reset
  shipped
  assert_eq "$(count verify)" 0 "no tests on this host"
  assert_eq "$(cat "$tmp/gh.calls")" "$(full_sha a)" "CI asked about the commit that ships"
  assert_has "$tmp/out.1" "https://ci/green" "and the run is named"
}

case_ci_red_refuses() {
  local conclusion
  for conclusion in failure cancelled timed_out startup_failure action_required; do
    reset
    ci default "completed $conclusion https://ci/red"
    refused "https://ci/red ($conclusion)"
  done
}

case_ci_skipped_alone_refuses() {
  reset
  ci default "completed skipped https://ci/skipped"
  refused "no verify run succeeded"
}

case_ci_unanswered_refuses() {
  reset
  touch "$tmp/gh-fails"
  refused "cannot ask GitHub"
}

case_ci_needs_every_run_of_the_commit() {
  reset
  ci default "completed success https://ci/push" "completed failure https://ci/pr"
  refused "https://ci/pr (failure)"
  reset
  ci default "completed skipped https://ci/pr" "completed success https://ci/push"
  shipped
}

# The guards of prod cannot be skipped, the CI check among them. (deploy.sh is the stub.)
case_ci_check_cannot_be_skipped_for_prod() {
  reset
  ci default "completed failure https://ci/red"
  SHIP_ID=1 ZK_SHIP_TARGET=prod ZK_SHIP_SKIP_GUARDS=1 "$tmp/a/deploy/ship.sh" >"$tmp/out.1" 2>&1 \
    && fail "a red prod ship succeeded"
  assert_has "$tmp/out.1" "https://ci/red (failure)" "refused by CI"
  assert_eq "$(events_of 1)" "" "nothing built, reset or deployed"
}

case_ci_waits_for_a_running_run() {
  local first
  for first in "queued - https://ci/run" "in_progress - https://ci/run"; do
    reset
    ci default "completed success https://ci/push" "$first"
    ship 1 a
    waiting_for_ci
    assert_has "$tmp/out.1" "https://ci/run" "naming the run"
    assert_eq "$(events_of 1)" "" "nothing starts before CI is done"
    ci default "completed success https://ci/push" "completed success https://ci/run"
    succeeded 1
    assert_eq "$(count deploy-test)" 1 "then it deploys"
  done
}

case_ci_run_that_fails_while_waited_for_refuses() {
  reset
  ci default "in_progress - https://ci/run"
  ship 1 a
  waiting_for_ci
  ci default "completed failure https://ci/run"
  ended 1
  assert_eq "$status" 1 "exit status"
  assert_eq "$(events_of 1)" "" "nothing built, reset or deployed"
}

case_ci_wait_is_bounded() {
  reset
  ci default "in_progress - https://ci/stuck"
  export ZK_CI_WAIT=1
  refused "still running after 1s"
}

case_ci_without_a_run_refuses() {
  reset
  ci default
  refused "no CI verify run"
}

case_ci_waits_for_the_run_of_a_fresh_push() {
  reset
  ci default
  export ZK_CI_APPEAR_WAIT=30
  ship 1 a
  waiting_for_ci
  assert_eq "$(events_of 1)" "" "nothing starts without a run"
  ci default "completed success https://ci/late"
  succeeded 1
}

# ci.yml skips a commit that changes only android/, desktop/, relay/ or site/.
case_ci_takes_an_ancestor_for_ignored_folders() {
  reset
  local green
  green=$(full_sha a)
  commit_to_main android/app.kt
  commit_to_main desktop/main.rs relay/index.ts site/page.mjs
  ci default
  ci "$green" "completed success https://ci/ancestor"
  shipped
  assert_has "$tmp/out.1" "https://ci/ancestor" "the ancestor's run"
}

case_ci_does_not_take_an_ancestor_when_other_files_differ() {
  reset
  local green
  green=$(full_sha a)
  commit_to_main android/app.kt src/main.rs
  commit_to_main relay/index.ts
  ci default
  ci "$green" "completed success https://ci/ancestor"
  refused "no CI verify run"
}

case_ci_does_not_look_past_a_red_ancestor() {
  reset
  local green
  green=$(full_sha a)
  commit_to_main android/one.kt
  ci "$(full_sha a)" "completed failure https://ci/red"
  commit_to_main android/two.kt
  ci default
  ci "$green" "completed success https://ci/ancestor"
  refused "https://ci/red (failure)"
}

case_ci_killed_wait_releases_the_lock() {
  reset
  ci default "in_progress - https://ci/run"
  export ZK_CI_POLL=60 # killed in its sleep
  touch "$tmp/linger"
  ship 1 a
  waiting_for_ci
  rm "$tmp/linger"
  kill "${pid_of[1]}"
  ended 1
  lock_free || fail "what the CI check started keeps the lock: $(fuser -v "$lock" 2>&1 || true)"
}

# What CI passed is what ships: the checkout may not move under the wait.
case_ci_refuses_a_checkout_that_moved_during_the_wait() {
  reset
  ci default "in_progress - https://ci/run"
  ship 1 a
  waiting_for_ci
  git -C "$tmp/a" commit -q --allow-empty -m local
  ci default "completed success https://ci/run"
  ended 1
  git -C "$tmp/a" reset -q --hard origin/main
  assert_eq "$status" 1 "exit status"
  assert_has "$tmp/out.1" "changed while waiting" "and why"
  assert_eq "$(events_of 1)" "" "nothing built, reset or deployed"
}

# ---- the pull request that proves a commit -----------------------------------------------------

# A PR's head, on origin only as pull/7/head: its branch is gone, and the checkout that ships never
# had it. Sets pr_head.
open_pr() {
  echo "$RANDOM$RANDOM" >>"$tmp/b/feature.rs"
  git -C "$tmp/b" add -- feature.rs
  git -C "$tmp/b" commit -qm feature
  pr_head=$(full_sha b)
  git -C "$tmp/b" push -qf origin "$pr_head:refs/pull/7/head"
  git -C "$tmp/b" reset -q --hard HEAD^
}
# The rebase merge of that PR: a new commit on main, whose own CI run is not done. Sets merged.
merge_pr() {
  git -C "$tmp/b" cherry-pick -x "$pr_head" >/dev/null
  git -C "$tmp/b" push -q origin HEAD:main
  git -C "$tmp/a" pull -q origin main
  merged=$(full_sha a)
  ci "$merged" "in_progress - https://ci/main"
}
pulls_of_merged() { # pulls_of_merged [repo of the head] [base] [merged_at]
  local at=${3:-'"2026-01-01T00:00:00Z"'}
  printf '[{"number":7,"merged_at":%s,"head":{"sha":"%s","repo":{"full_name":"%s"}},"base":{"ref":"%s","repo":{"full_name":"acme/zirkular"}}}]\n' \
    "$at" "$pr_head" "${1:-acme/zirkular}" "${2:-main}" >"$tmp/pulls/$merged"
}
green_pr() { # a merged PR with a green run, while main's own run is not done
  reset
  open_pr
  merge_pr
  pulls_of_merged
  ci "$pr_head" "completed success https://ci/pr"
}
waits_for_main() { # waits_for_main <why>: the ship waits for the commit's own run, then ships on it
  ship 1 a
  wait_for "ship 1 to wait for main's run ($1)" grep -q "waiting for CI" "$tmp/out.1"
  assert_eq "$(events_of 1)" "" "nothing starts before main's run is done ($1)"
  ci "$merged" "completed success https://ci/main"
  succeeded 1
  assert_has "$tmp/out.1" "passed on ${merged:0:8}: https://ci/main" "shipped on main's run ($1)"
}

case_ci_same_tree_pr_ships_without_waiting() {
  local own
  for own in "in_progress - https://ci/main" "queued - https://ci/main" ""; do
    green_pr
    ci "$merged" ${own:+"$own"}
    shipped
    assert_has "$tmp/out.1" "PR #7" "naming the PR that proved it"
    assert_has "$tmp/out.1" "https://ci/pr" "and its run"
    assert_lacks "$tmp/out.1" "waiting for CI" "without waiting for main's run ($own)"
  done
}

case_ci_pr_of_another_tree_waits() {
  reset
  open_pr
  commit_to_main other.rs # the PR head lacks it
  merge_pr
  pulls_of_merged
  ci "$pr_head" "completed success https://ci/pr"
  waits_for_main "main has a commit the PR head lacks"

  reset
  open_pr
  merge_pr
  git -C "$tmp/b" checkout -q --detach "$pr_head" # the PR head has a commit that did not land
  echo more >>"$tmp/b/feature.rs"
  git -C "$tmp/b" commit -qam more
  pr_head=$(full_sha b)
  git -C "$tmp/b" push -qf origin "$pr_head:refs/pull/7/head"
  git -C "$tmp/b" checkout -q main
  pulls_of_merged
  ci "$pr_head" "completed success https://ci/pr"
  waits_for_main "the PR head has more than what landed"
}

# The PR's run tested its head merged with a main that had a commit the head lacks. That the commit
# was taken back before the merge makes the trees equal, not what ran.
case_ci_pr_behind_main_waits() {
  reset
  open_pr
  commit_to_main other.rs
  git -C "$tmp/b" revert --no-edit HEAD >/dev/null
  git -C "$tmp/b" push -q origin HEAD:main
  merge_pr
  assert_eq "$(git -C "$tmp/b" rev-parse "HEAD^{tree}")" "$(git -C "$tmp/b" rev-parse "$pr_head^{tree}")" \
    "the trees are equal"
  pulls_of_merged
  ci "$pr_head" "completed success https://ci/pr"
  waits_for_main "main had commits the PR head lacked"
}

case_ci_pr_without_a_green_run_waits() {
  local run
  for run in "completed failure https://ci/pr" "in_progress - https://ci/pr" \
    "completed skipped https://ci/pr" "" unanswered; do
    green_pr
    ci "$pr_head" ${run:+"$run"}
    waits_for_main "the PR's run is: ${run:-none}"
  done
}

case_ci_pr_that_is_no_proof_waits() {
  green_pr
  pulls_of_merged someone/zirkular
  waits_for_main "a PR from a fork"
  green_pr
  pulls_of_merged acme/zirkular topic
  waits_for_main "a PR into another branch"
  green_pr
  pulls_of_merged acme/zirkular main null
  waits_for_main "a PR that is not merged"
  green_pr
  echo '[]' >"$tmp/pulls/$merged"
  waits_for_main "no PR"
  green_pr
  git -C "$tmp/b" push -q origin :refs/pull/7/head
  waits_for_main "the head cannot be fetched"
  green_pr
  touch "$tmp/gh-api-fails"
  waits_for_main "GitHub does not say which PR"
}

case_ci_green_pr_does_not_outweigh_a_red_main_run() {
  green_pr
  ci "$merged" "completed failure https://ci/red"
  refused "https://ci/red (failure)"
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
  pre_recipes_refuse_while_shipping
  ship_waits_for_a_deploy_pre
  ship_waits_for_a_pre_reset
  build_child_does_not_keep_the_lock
  orphaned_deploy_pre_keeps_the_lock
  orphaned_pre_reset_keeps_the_lock
  deploy_env_does_not_reach_the_build
  ci_green_ships_without_running_the_tests
  ci_red_refuses
  ci_skipped_alone_refuses
  ci_unanswered_refuses
  ci_needs_every_run_of_the_commit
  ci_check_cannot_be_skipped_for_prod
  ci_waits_for_a_running_run
  ci_run_that_fails_while_waited_for_refuses
  ci_wait_is_bounded
  ci_without_a_run_refuses
  ci_waits_for_the_run_of_a_fresh_push
  ci_takes_an_ancestor_for_ignored_folders
  ci_does_not_take_an_ancestor_when_other_files_differ
  ci_does_not_look_past_a_red_ancestor
  ci_killed_wait_releases_the_lock
  ci_refuses_a_checkout_that_moved_during_the_wait
  ci_same_tree_pr_ships_without_waiting
  ci_pr_of_another_tree_waits
  ci_pr_behind_main_waits
  ci_pr_without_a_green_run_waits
  ci_pr_that_is_no_proof_waits
  ci_green_pr_does_not_outweigh_a_red_main_run
)
for c in "${cases[@]}"; do "case_$c"; done
echo "ship tests: ok"
