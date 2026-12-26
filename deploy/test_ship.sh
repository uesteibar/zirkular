#!/usr/bin/env bash
# Isolated test for deploy/ship.sh, ci-gate.sh and the ship lock (rollback.sh, pre.sh, lib.sh): fake
# HOME, a temp repo with a bare origin holding copies of the real scripts and justfile, and stubs for
# everything that would touch the host or GitHub. Guards are on. Never touches this host, its
# services or the real lock.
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
REAL_SQLITE="$(command -v sqlite3)"
export REAL_SQLITE
export TMPDIR="$tmp/tmpdir" # a ship's download folder lands here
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
builds="$tmp/builds" # the assets of the server-builds release
mkdir -p "$(dirname "$lock")" "$tmp/stubs" "$TMPDIR"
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

# GitHub. The `verify` runs that main's pushes made for a commit are the lines of $ZK_T/ci/<sha>,
# else of $ZK_T/ci/default, each "<status> <conclusion> <url>". With $ZK_T/gh-fails it cannot say,
# and neither for a commit whose line is "unanswered". The assets of the server-builds release are
# the files of $ZK_T/builds; $ZK_T/gh-view-fails and gh-download-fails break those two questions.
stub "$tmp/stubs/gh" <<'EOF'
#!/usr/bin/env bash
. stub-lib
linger
down() { echo "gh: HTTP 502" >&2; exit 1; }
case "$*" in
  "run list --workflow ci.yml --branch main --event push --commit "*)
    sha=${10}
    echo "$sha" >>"$ZK_T/gh.calls"
    [ ! -e "$ZK_T/gh-fails" ] || down
    runs="$ZK_T/ci/$sha"
    [ -f "$runs" ] || runs="$ZK_T/ci/default"
    [ "$(cat "$runs")" != unanswered ] || down
    cat "$runs"
    ;;
  "release view server-builds --json assets --jq .assets[].name")
    echo view >>"$ZK_T/gh.calls"
    [ ! -e "$ZK_T/gh-view-fails" ] || down
    ls "$ZK_T/builds"
    ;;
  "release download server-builds -p "*" -O "*)
    echo "download $5" >>"$ZK_T/gh.calls"
    [ ! -e "$ZK_T/gh-download-fails" ] || down
    cp "$ZK_T/builds/$5" "$7" || exit 1
    case "$5" in *.gz) event download; hold "download.${SHIP_ID:-0}" ;; esac
    ;;
  *) echo "gh stub: unexpected: $*" >&2; exit 2 ;;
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
# Like the real one, it reads the binary it was given as it starts.
if [ $# -gt 1 ]; then
  echo "$2" >>"$ZK_T/binaries"
  sha256sum "$2" | cut -d' ' -f1 >>"$ZK_T/installed"
  sha=$("$2" version 8>&-)
else
  sha=$(git rev-parse --short=8 HEAD)
fi
hold "deploy-$1.${SHIP_ID:-0}"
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
  rm -f "${tmp:?}"/out.* "${tmp:?}"/gate.* "${tmp:?}"/at.* "${tmp:?}"/open.* "${tmp:?}"/running.* "${tmp:?}/no-health" "${tmp:?}/linger"
  rm -rf "${tmp:?}/ci" "${tmp:?}/gh.calls" "${tmp:?}/gh-fails" "${tmp:?}/gh-view-fails" "${tmp:?}/gh-download-fails"
  rm -rf "${builds:?}" "${tmp:?}/binaries" "${tmp:?}/installed"
  mkdir "$tmp/ci" "$builds"
  ci default "completed success https://ci/green"
  export ZK_CI_POLL=0.05 ZK_CI_APPEAR_WAIT=0
  unset ZK_CI_WAIT
  rm -f "${HOME:?}/.config/zirkular/deploy.env"
  : >"$tmp/events"
  git -C "$tmp/a" pull -q origin main
  git -C "$tmp/b" pull -q origin main
  publish_build "$(full_sha a)"
  wait_for "the lock of the previous case to be free" lock_free
}
ci() { # ci <sha|default> [run...]: the verify runs GitHub has for it, none without a run
  local sha=$1
  shift
  { [ "$#" -eq 0 ] || printf '%s\n' "$@"; } >"$tmp/ci/$sha.new"
  mv "$tmp/ci/$sha.new" "$tmp/ci/$sha"
}
full_sha() { git -C "$tmp/$1" rev-parse HEAD; }
asset_of() { echo "zirkular-main-1-$1-linux-x86_64.gz"; } # asset_of <full sha>
file_sha() { sha256sum "$1" | cut -d' ' -f1; }
# publish_build <full sha> [what its binary says it is]: what CI puts on server-builds for a commit of
# main. The "binary" is a script, and $tmp/published.<sha> keeps it as it was before the gzip.
publish_build() {
  local sha=$1 says=${2:-${1:0:8}} name
  name=$(asset_of "$sha")
  printf '#!/usr/bin/env bash\n# build of %s\n. stub-lib\n[ "$1" != version ] || { linger; echo "%s"; }\n' \
    "$sha" "$says" >"$tmp/published.$sha"
  gzip -n -c "$tmp/published.$sha" >"$builds/$name"
  build_json "$sha"
}
build_json() { # build_json <full sha>: <sha>.json, of the files as they are now
  local sha=$1 name
  name=$(asset_of "$sha")
  jq -n --arg commit "$sha" --arg url "https://github.com/acme/zirkular/releases/download/server-builds/$name" \
    --arg sha256 "$(file_sha "$builds/$name")" --arg unpacked "$(file_sha "$tmp/published.$sha")" \
    '{commit: $commit, binaries: {"linux-x86_64": {url: $url, sha256: $sha256, unpacked_sha256: $unpacked}}}' \
    >"$builds/$sha.json"
}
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
  gate download.1
  ship 1 a
  at_gate download.1
  ship 2 a
  waiting 2
  assert_has "$tmp/out.2" "pid ${pid_of[1]}," "the wait names the holder's pid"
  assert_has "$tmp/out.2" "sha $(sha_of a)," "and its sha"
  grep -qE 'held by ship \(.*started [0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:]{8}Z\)' "$tmp/out.2" \
    || fail "and when it started"
  assert_eq "$(count download)" 1 "the second ship does not download while the first runs"
  open_gate download.1
  succeeded 1
  succeeded 2
  assert_has "$tmp/out.2" "test already runs $(built_sha_of a)" "the second ship says there is nothing to do"
  assert_eq "$(count download)" 1 "one download"
  assert_eq "$(count pre-reset)" 1 "one rehearsal reset"
  assert_eq "$(count deploy-pre)" 1 "one rehearsal deploy"
  assert_eq "$(count deploy-test)" 1 "one deploy"
}

case_origin_moves_while_waiting() {
  reset
  gate download.1
  ship 1 a
  at_gate download.1
  ship 2 a
  waiting 2
  git -C "$tmp/b" commit -q --allow-empty -m moved
  git -C "$tmp/b" push -q origin HEAD:main
  open_gate download.1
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
  assert_eq "$(count download)" 1 "the other checkout has not started"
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
  touch "$tmp/gh-fails" "$tmp/gh-view-fails" "$tmp/gh-download-fails" # GitHub is down
  SHIP_ID=1 ZK_SHIP_TARGET=test ZK_SHIP_SKIP_GUARDS=1 "$tmp/a/deploy/ship.sh" >"$tmp/out.1" 2>&1 \
    || fail "a rehearsal of a dirty tree runs"
  [ ! -e "$tmp/gh.calls" ] || fail "a rehearsal without guards does not ask GitHub"
  assert_eq "$(count build)" 1 "it builds the checkout"
  [ ! -e "$tmp/binaries" ] || fail "and deploys that build, not a downloaded one"
  rm "${tmp:?}/a/untracked"
  assert_eq "$(count deploy-test)" 1 "a dirty tree deploys although HEAD's sha is running"
}

case_killed_ship_releases_the_lock() {
  reset
  touch "$tmp/linger" # the CI check and the download leave children behind
  gate download.1
  ship 1 a
  at_gate download.1
  rm "${tmp:?}/linger"
  local child
  child=$(tail -n1 "$tmp/lingering")
  kill "${pid_of[1]}"
  ended 1
  kill -0 "$child" || fail "the child of the download should still be alive"
  ship 2 a
  succeeded 2
  assert_lacks "$tmp/out.2" "waiting for the ship lock" "the next ship does not wait"
  open_gate download.1
  wait_for "the orphaned download to exit" gone "$(cat "$tmp/at.download.1")"
}

case_nothing_left_behind_keeps_the_lock() {
  reset
  touch "$tmp/linger" # git, gh, the downloaded binary and prune each leave a child behind
  ship 1 a
  succeeded 1
  rm "${tmp:?}/linger"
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
  rm "${tmp:?}/linger"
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
  assert_eq "$(count download)" 1 "nothing starts while the orphaned deploy runs"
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
  gate download.1
  ship 1 a
  at_gate download.1
  roll
  assert_eq "$code" 1 "rollback refuses at once"
  assert_has "$tmp/out.rollback" "rollback refused" "and says so"
  assert_has "$tmp/out.rollback" "ship (pid ${pid_of[1]}, sha $(sha_of a)," "naming the holder"
  assert_has "$tmp/out.rollback" "kill ${pid_of[1]}" "and how to stop it"
  assert_eq "$("$HOME/.local/share/zirkular-test/bin/zirkular" version)" new1 "nothing changed"
  open_gate download.1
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
  gate download.1
  ship 1 a
  at_gate download.1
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
  open_gate download.1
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
  rm "${tmp:?}/linger"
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
  untouched
  lock_free || fail "a refused ship keeps the lock"
  nothing_left
}
# A download is all a refused ship may have done: nothing built, reset or deployed.
untouched() {
  assert_eq "$(events_of 1 | tr ' ' '\n' | grep -vx download || true)" "" "nothing built, reset or deployed"
}
nothing_left() { assert_eq "$(ls -A "$TMPDIR")" "" "the download folder is removed"; }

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
  assert_eq "$(count build)" 0 "and no compiling"
  assert_eq "$(head -n1 "$tmp/gh.calls")" "$(full_sha a)" "CI asked about the commit that ships"
  assert_has "$tmp/out.1" "https://ci/green" "and the run is named"
}

case_ci_red_refuses() {
  local conclusion
  for conclusion in failure cancelled timed_out startup_failure action_required; do
    reset
    ci default "completed $conclusion https://ci/red"
    refused "https://ci/red ($conclusion)"
    assert_has "$tmp/out.1" "gh run rerun red --failed" "and how to re-run it"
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
  ci default "completed success https://ci/push" "completed failure https://ci/other"
  refused "https://ci/other (failure)"
  reset
  ci default "completed skipped https://ci/other" "completed success https://ci/push"
  shipped
}

# The guards of prod cannot be skipped, the CI check among them. (deploy.sh is the stub.)
case_ci_check_cannot_be_skipped_for_prod() {
  reset
  ci default "completed failure https://ci/red"
  SHIP_ID=1 ZK_SHIP_TARGET=prod ZK_SHIP_SKIP_GUARDS=1 "$tmp/a/deploy/ship.sh" >"$tmp/out.1" 2>&1 \
    && fail "a red prod ship succeeded"
  assert_has "$tmp/out.1" "https://ci/red (failure)" "refused by CI"
  untouched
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
  untouched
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
  assert_eq "$(cat "$tmp/running.$target_port")" "${green:0:8}" "and the ancestor's build"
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
  rm "${tmp:?}/linger"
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
  untouched
}

# ---- the build CI published ----------------------------------------------------------------------

# The same file, the published one, goes to pre and to prod; it never lands in target/, and nothing
# of the download stays behind.
case_ships_the_published_build() {
  reset
  shipped
  local published
  published=$(file_sha "$tmp/published.$(full_sha a)")
  assert_eq "$(cat "$tmp/installed")" "$published"$'\n'"$published" "pre and prod get the published bytes"
  assert_eq "$(uniq "$tmp/binaries" | wc -l)" 1 "one file for both"
  assert_eq "$(count download)" 1 "downloaded once"
  [ ! -e "$tmp/a/target" ] || fail "the download is not written under target/"
  nothing_left
}

# The file is what ends the wait: main's run publishes it before it turns green.
case_waits_for_mains_run_to_publish() {
  reset
  rm "${builds:?}"/*
  ci default "in_progress - https://ci/main"
  ship 1 a
  waiting_for_ci
  assert_eq "$(events_of 1)" "" "nothing starts before the build is there"
  publish_build "$(full_sha a)"
  ci default "completed success https://ci/main"
  succeeded 1
  assert_eq "$(count deploy-test)" 1 "then it deploys"
}

case_wrong_build_refuses() {
  local sha gz
  reset
  sha=$(full_sha a) gz=$(asset_of "$(full_sha a)")
  echo more >>"$builds/$gz"
  refused "sha256 of $gz"

  reset
  echo '# changed' >>"$tmp/published.$sha" # <sha>.json now names other bytes than the gzip holds
  build_json "$sha"
  refused "unpacked_sha256"

  reset
  echo "not a gzip" >"$builds/$gz"
  build_json "$sha"
  refused "cannot unpack $gz"

  reset
  publish_build "$sha" 0badc0de
  refused "says it is '0badc0de', not ${sha:0:8}"

  reset
  printf '#!/usr/bin/env bash\nexit 3\n' >"$tmp/published.$sha"
  gzip -n -c "$tmp/published.$sha" >"$builds/$gz"
  build_json "$sha"
  refused "does not run here"

  reset
  echo '{"binaries": {}}' >"$builds/$sha.json"
  refused "names no linux-x86_64 binary"
}

case_build_that_is_gone_refuses() {
  local sha
  reset
  sha=$(full_sha a)
  rm "${builds:?}/$sha.json"
  refused "newest 20 builds"
  reset
  rm "${builds:?}/$(asset_of "$sha")"
  refused "cannot download $(asset_of "$sha")"
}

# No local build instead: it refuses, and says where the way out is written.
case_github_down_refuses() {
  local broken
  for broken in gh-fails gh-view-fails gh-download-fails; do
    reset
    touch "$tmp/$broken"
    refused "GitHub"
    assert_has "$tmp/out.1" "docs/deploy.md" "and how to deploy without it ($broken)"
  done
}

# An Android-only HEAD has the build of its ancestor: nothing to ship when the target runs that.
case_nothing_to_ship_after_an_ignored_commit() {
  reset
  local built
  built=$(full_sha a)
  echo "${built:0:8}" >"$tmp/running.$target_port"
  commit_to_main android/app.kt
  ci default
  ci "$built" "completed success https://ci/ancestor"
  ship 1 a
  succeeded 1
  assert_has "$tmp/out.1" "nothing to ship: test already runs ${built:0:8}" "and says so"
  assert_eq "$(events_of 1)" "" "nothing downloaded, reset or deployed"
}

# The real deploy.sh, on a copy, with a binary as its argument. It reads it as it starts, so a ship
# that is killed, and removes its download, leaves a deploy that still works.
case_deploy_installs_the_binary_it_is_given() {
  reset
  local repo="$tmp/given" dir="$tmp/given-download" home="$HOME/.local/share/zirkular-test"
  mkdir -p "$repo/deploy" "$dir" "$home" "$tmp/vanishing"
  cp "$root/deploy/deploy.sh" "$root/deploy/lib.sh" "$repo/deploy/"
  printf '#!/usr/bin/env bash\n[ "$1" != version ] || echo g1ven\n' | stub "$dir/zirkular"
  cp "$dir/zirkular" "$tmp/given-bytes"
  : >"$home/zirkular.db"
  # The database backup runs between the start and the install: the download goes away there.
  stub "$tmp/vanishing/sqlite3" <<STUB
#!/usr/bin/env bash
dir="$dir"
rm -rf "\${dir:?}"
file=\${2#*\'}
: >"\${file%\'}"
STUB
  echo g1ven >"$tmp/running.$target_port"
  PATH="$tmp/vanishing:$PATH" "$repo/deploy/deploy.sh" test "$dir/zirkular" \
    >"$tmp/out.1" 2>&1 || fail "deploy.sh test <binary>"
  cmp -s "$home/bin/zirkular" "$tmp/given-bytes" || fail "installed the binary it was given"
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
  ships_the_published_build
  waits_for_mains_run_to_publish
  wrong_build_refuses
  build_that_is_gone_refuses
  github_down_refuses
  nothing_to_ship_after_an_ignored_commit
  deploy_installs_the_binary_it_is_given
)
for c in "${cases[@]}"; do "case_$c"; done
echo "ship tests: ok"
