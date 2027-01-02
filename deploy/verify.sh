#!/usr/bin/env bash
# What `just verify` runs: every part, side by side, each with its own log. CI (ci.yml) runs the same
# parts over several jobs: `deploy/verify.sh <part>...`. The parts are listed here and nowhere else,
# and every run fails while no job of ci.yml names one. Exit is non-zero when any part failed.
set -uo pipefail
cd "$(dirname "$0")/.."

CI_YML=.github/workflows/ci.yml
export LAW_SHARDS=2

declare -A parts=()
order=()
part() { order+=("$1"); parts[$1]=$2; } # part <name> <command>

# Every Rust test target but the laws, as cargo finds them.
targets=()
for file in tests/*.rs tests/*/main.rs; do
  [ -e "$file" ] || continue
  name=${file#tests/}; name=${name%.rs}; name=${name%/main}
  [ "$name" = laws ] || targets+=(--test "$name")
done

# The laws are the longest tests, so they are split: every LAW_SHARDS-th one, by the list the test
# binary gives, so a new law lands in a shard by itself.
law_shard() { # law_shard <1..LAW_SHARDS>
  local names
  names=$(cargo test --test laws -- --list --format terse | sed -n 's/: test$//p' |
    awk -v n="$LAW_SHARDS" -v i="$1" 'NR % n == i % n')
  [ -n "$names" ]
  # shellcheck disable=SC2086
  cargo test --test laws -- --exact $names
}
export -f law_shard

part lint 'cargo fmt --check; cargo clippy --all-targets -- -D warnings'
# The web build rewrites web/dist, which debug builds of the server read from disk: it comes after
# cargo test, so no test sees a half-written folder, and so does the scratch test, which runs both.
# The touch-fields and parent-crumb tests need a Chrome or Chromium (CI's runner has one).
part test "cargo test --lib --bins ${targets[*]}; cargo test --doc; (cd web && npm run build); node --test tools/scratch/scratch.test.ts tools/scratch/touch-fields.test.ts tools/scratch/parent-crumb.test.ts"
for ((shard = 1; shard <= LAW_SHARDS; shard++)); do part "laws-$shard" "law_shard $shard"; done
part web 'cd web && npm run typecheck && npm test'
part zk-wait 'PYTHONDONTWRITEBYTECODE=1 python3 tools/zk-wait/test_zk_wait.py'
part zk-auto 'PYTHONDONTWRITEBYTECODE=1 python3 tools/zk-auto/test_zk_auto.py'
part zk-auto-adapters 'PYTHONDONTWRITEBYTECODE=1 python3 tools/zk-auto/test_adapters.py'
part pre-reset deploy/test_pre_reset.sh
part preview deploy/test_preview.sh
part backup deploy/test_backup.sh
part rollback deploy/test_rollback.sh
part ship deploy/test_ship.sh
part publish deploy/test_publish.sh
part changelog tools/test_changelog.sh
part install deploy/test_install.sh
part verify deploy/test_verify.sh
part warm-worktree tools/test_warm_worktree.sh
part complexity 'npm ci --ignore-scripts --prefix tools/complexity; node --test "tools/complexity/*.test.ts"'

# A part that no job of CI names would never run there, and nothing would say so.
in_ci=" $(sed -n 's/^ *- parts: *//p' "$CI_YML" | tr '\n' ' ') "
for name in "${order[@]}"; do
  [[ $in_ci == *" $name "* ]] || { echo "$CI_YML: no job runs the part '$name' of deploy/verify.sh" >&2; exit 1; }
done

wanted=("$@")
[ $# -gt 0 ] || wanted=("${order[@]}")
for name in "${wanted[@]}"; do
  [ -n "${parts[$name]+known}" ] || { echo "no part '$name'; the parts: ${order[*]}" >&2; exit 2; }
done

logs=$(mktemp -d "${TMPDIR:-/tmp}/zk-verify.XXXXXX")
trap 'rm -rf "${logs:?}"' EXIT

pids=()
for name in "${wanted[@]}"; do
  (
    SECONDS=0
    bash -euo pipefail -c "${parts[$name]}" >"$logs/$name.log" 2>&1
    status=$?
    echo "$SECONDS" >"$logs/$name.seconds"
    exit "$status"
  ) &
  pids+=($!)
done

failed=()
for i in "${!wanted[@]}"; do
  name=${wanted[$i]}
  if wait "${pids[$i]}"; then
    echo "ok     $name ($(cat "$logs/$name.seconds") s)"
  else
    echo "FAILED $name ($(cat "$logs/$name.seconds") s)"
    failed+=("$name")
  fi
done

for name in "${failed[@]}"; do
  echo
  echo "=== $name log ==="
  cat "$logs/$name.log"
done

[ ${#failed[@]} -eq 0 ]
