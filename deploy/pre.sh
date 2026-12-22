#!/usr/bin/env bash
# What changes pre outside a ship, under the ship lock (lock_ship in lib.sh).
#   deploy/pre.sh deploy     (what `just deploy-pre` runs: build, then deploy.sh pre)
#   deploy/pre.sh reset      (what `just pre-reset` runs: pre-reset.sh)
# While the lock is held it refuses at once. ship.sh holds it already and calls pre-reset.sh and
# deploy.sh itself. fd 8 is the lock: closed for the build, which may leave a process behind,
# inherited by deploy.sh and pre-reset.sh, so one that outlives a killed script still holds it.
set -euo pipefail
cd "$(dirname "$0")/.."
# Not exported: deploy.sh and pre-reset.sh read deploy.env themselves, the build never does.
ZK_SKIP_DEPLOY_ENV=1
. deploy/lib.sh

case "${1:-}" in
  deploy)
    lock_ship deploy-pre
    just build 8>&-
    deploy/deploy.sh pre
    ;;
  reset)
    lock_ship pre-reset
    deploy/pre-reset.sh
    ;;
  *) echo "usage: pre.sh deploy|reset" >&2; exit 2 ;;
esac
