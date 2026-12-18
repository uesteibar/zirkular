#!/usr/bin/env bash
# The only path to prod: guards -> verify -> build -> rehearse on pre -> deploy prod -> summary.
#   deploy/ship.sh                       (what `just ship` runs)
# To rehearse the scripts themselves without touching prod:
#   ZK_SHIP_TARGET=test ZK_SHIP_SKIP_GUARDS=1 deploy/ship.sh
# ZK_SHIP_SKIP_GUARDS is ignored when the target is prod.
set -euo pipefail
cd "$(dirname "$0")/.."

target="${ZK_SHIP_TARGET:-prod}"
rehearsal="pre"

refuse() { echo "ship refused: $1" >&2; exit 1; }

if [ "$target" = prod ] || [ "${ZK_SHIP_SKIP_GUARDS:-}" != 1 ]; then
  branch=$(git rev-parse --abbrev-ref HEAD)
  [ "$branch" = main ] || refuse "on branch '$branch', ship only from main."
  [ -z "$(git status --porcelain)" ] || refuse "the working tree is not clean (commit or stash first)."
  git fetch --quiet origin main || refuse "cannot fetch origin/main."
  [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] \
    || refuse "HEAD ($(git rev-parse --short HEAD)) is not origin/main ($(git rev-parse --short origin/main)); push or pull first."
fi

just verify
just build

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
deploy/preview.sh prune || echo "warning: previews-prune failed; run 'just previews-prune' by hand." >&2

echo "SHIPPED $target sha=$sha backup=$backup_file rehearsal=$rehearsal ok (sha $rehearsal_sha)"
