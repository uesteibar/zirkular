#!/usr/bin/env bash
# The only path to prod: guards -> green CI -> build -> rehearse on pre -> deploy prod -> summary.
#   deploy/ship.sh                       (what `just ship` runs)
# To rehearse the scripts themselves without touching prod:
#   ZK_SHIP_TARGET=test ZK_SHIP_SKIP_GUARDS=1 deploy/ship.sh
# ZK_SHIP_SKIP_GUARDS is ignored when the target is prod. The CI check (ci-gate.sh) is a guard: the
# tests run on GitHub, not on this host.
# One ship or rollback at a time on this host (lock_ship in lib.sh): a second ship waits, then runs
# its guards, and does nothing when the target already runs its HEAD. fd 8 is the lock: closed for
# whatever may leave a process behind, inherited by pre-reset.sh and deploy.sh, so a deploy that
# outlives a killed ship still holds it.
set -euo pipefail
cd "$(dirname "$0")/.."
ZK_SKIP_DEPLOY_ENV=1
. deploy/lib.sh
. deploy/ci-gate.sh

target="${ZK_SHIP_TARGET:-prod}"
rehearsal="pre"

refuse() { echo "ship refused: $1" >&2; exit 1; }

load_env "$target"
lock_ship ship

guarded=no
if [ "$target" = prod ] || [ "${ZK_SHIP_SKIP_GUARDS:-}" != 1 ]; then guarded=yes; fi

if [ "$guarded" = yes ]; then
  branch=$(git rev-parse --abbrev-ref HEAD)
  [ "$branch" = main ] || refuse "on branch '$branch', ship only from main."
  [ -z "$(git status --porcelain 8>&-)" ] || refuse "the working tree is not clean (commit or stash first)."
  git fetch --quiet origin main 8>&- || refuse "cannot fetch origin/main."
  [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] \
    || refuse "HEAD ($(git rev-parse --short HEAD)) is not origin/main ($(git rev-parse --short origin/main)); push or pull first."
fi

# 8 digits: what a build says of itself (SHA_LEN in build_identity.rs).
head_sha=$(git rev-parse --short=8 HEAD)
if [ -z "$(git status --porcelain 8>&-)" ] && [ "$(running_health_sha)" = "$head_sha" ]; then
  echo "nothing to ship: $target already runs $head_sha (HEAD)."
  exit 0
fi

if [ "$guarded" = yes ]; then
  checked=$(git rev-parse HEAD)
  require_green_ci "$checked"
  [ "$(git rev-parse HEAD)" = "$checked" ] && [ -z "$(git status --porcelain 8>&-)" ] \
    || refuse "the checkout changed while waiting for CI; run \`just ship\` again."
fi

just build 8>&-

echo "== rehearsal on $rehearsal =="
deploy/pre-reset.sh
log=$(mktemp); trap 'rm -f "$log"' EXIT
deploy/deploy.sh "$rehearsal" | tee "$log"
rehearsal_out=$(cat "$log")
rehearsal_sha=$(sed -n 's/^DEPLOY_RESULT .*sha=\([^ ]*\) .*/\1/p' <<<"$rehearsal_out")

echo "== deploy $target =="
deploy/deploy.sh "$target" | tee "$log"
out=$(cat "$log")
sha=$(sed -n 's/^DEPLOY_RESULT .*sha=\([^ ]*\) .*/\1/p' <<<"$out")
backup_file=$(sed -n 's/^DEPLOY_RESULT .*backup=\(.*\)$/\1/p' <<<"$out")

# Best effort: previews whose PR is now merged or closed go away. Never blocks a ship.
deploy/preview.sh prune 8>&- || echo "warning: previews-prune failed; run 'just previews-prune' by hand." >&2

echo "SHIPPED $target sha=$sha backup=$backup_file rehearsal=$rehearsal ok (sha $rehearsal_sha)"
