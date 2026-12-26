#!/usr/bin/env bash
# What `just verify` runs, which is CI's job (ci.yml). Cargo steps run in order while the web,
# Python and deploy steps run beside them, each job with its own log. Exit is non-zero when any
# job failed.
set -uo pipefail
cd "$(dirname "$0")/.."

logs=$(mktemp -d "${TMPDIR:-/tmp}/zk-verify.XXXXXX")
trap 'rm -rf "${logs:?}"' EXIT

names=()
pids=()

start() { # start <name> <command>: run in the background, log to $logs/<name>.log
  local name=$1; shift
  names+=("$name")
  bash -euo pipefail -c "$1" >"$logs/$name.log" 2>&1 &
  pids+=($!)
}

# The web build rewrites web/dist, which debug builds of the server read from disk:
# it runs after cargo test, in the same job, so no test sees a half-written folder.
start cargo 'cargo fmt --check; cargo clippy --all-targets -- -D warnings; cargo test; cd web && npm run build'
start web 'cd web && npm run typecheck && npm test'
start zk-wait 'PYTHONDONTWRITEBYTECODE=1 python3 tools/zk-wait/test_zk_wait.py'
start zk-auto 'PYTHONDONTWRITEBYTECODE=1 python3 tools/zk-auto/test_zk_auto.py'
start pre-reset 'deploy/test_pre_reset.sh'
start preview 'deploy/test_preview.sh'
start backup 'deploy/test_backup.sh'
start rollback 'deploy/test_rollback.sh'
start ship 'deploy/test_ship.sh'
# It runs the binary and web/dist of the cargo job, the first one, so it starts when that is done.
wait "${pids[0]}" && start scratch 'node --test tools/scratch/scratch.test.ts'

failed=()
for i in "${!names[@]}"; do
  if wait "${pids[$i]}"; then
    echo "ok     ${names[$i]}"
  else
    echo "FAILED ${names[$i]}"
    failed+=("${names[$i]}")
  fi
done

for name in "${failed[@]}"; do
  echo
  echo "=== $name log ==="
  cat "$logs/$name.log"
done

[ ${#failed[@]} -eq 0 ]
