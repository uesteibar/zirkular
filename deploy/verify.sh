#!/usr/bin/env bash
# What `just verify` runs. Cargo steps run in order while the web, Python and deploy
# steps run beside them, each job with its own log. Exit is non-zero when any job failed.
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

start cargo 'cargo fmt --check; cargo clippy --all-targets -- -D warnings; cargo test'
start web 'cd web && npm run typecheck && npm test && npm run build'
start zk-wait 'PYTHONDONTWRITEBYTECODE=1 python3 tools/zk-wait/test_zk_wait.py'
start zk-auto 'PYTHONDONTWRITEBYTECODE=1 python3 tools/zk-auto/test_zk_auto.py'
start pre-reset 'deploy/test_pre_reset.sh'
start preview 'deploy/test_preview.sh'
start backup 'deploy/test_backup.sh'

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
