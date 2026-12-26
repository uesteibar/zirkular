#!/usr/bin/env bash
# Deploy a release binary to one environment on this host (systemd user units), with a health check and rollback.
#   deploy/deploy.sh prod|pre|test [binary]      (environments: deploy/lib.sh)
# The binary is the checkout's build (`just build`) unless one is given: ship.sh gives the one it
# downloaded.
# Order: back up the database and the attached files (prod, test) -> keep the current binary as bin/zirkular.prev ->
# install the new one -> restart -> poll /api/health for the new build's SHA (~20 s).
# On failure the previous binary is restored, restarted and checked, and the script exits 1.
# Migrations are additive and an older binary ignores newer schema versions, so a binary
# rollback is enough; the backup is there if data must be restored by hand. The exception is a
# binary from before workspaces on a database that has several: rollback.sh refuses that one.
# ZK_EXPECT_SHA overrides the expected SHA (to rehearse a failed deploy).
set -euo pipefail
cd "$(dirname "$0")/.."
. deploy/lib.sh
load_env "${1:?usage: deploy.sh prod|pre|test [binary]}"

new="${2:-target/release/zirkular}"
[ -x "$new" ] || { echo "no $new: run just build, or give the binary to deploy" >&2; exit 2; }
expected="${ZK_EXPECT_SHA:-$("$new" version)}"

mkdir -p "$home/bin"
# Copied first: a ship that is stopped removes its download while this script goes on.
install -m 755 "$new" "$bin.new"
backup_file="none"
if [ "$backup" = yes ] && [ -f "$home/zirkular.db" ]; then
  mkdir -p "$backups" && chmod 700 "$backups"
  backup_file="$backups/$(date +%Y%m%d-%H%M%S).db"
  sqlite3 "$home/zirkular.db" ".backup '$backup_file'"
  backup_file_dirs "$home" "${backup_file%.db}"
  prune_backups "$backups" 30   # keep the last 30
  echo "backup: $backup_file"
fi

had_current=no
if [ -f "$bin" ]; then
  had_current=yes
  cp -p "$bin" "$bin.prev.new" && mv "$bin.prev.new" "$prev"
fi
mv "$bin.new" "$bin"
ZIRKULAR_HOME="$home" "$bin" init >/dev/null
install_unit
systemctl --user enable "$name.service" >/dev/null 2>&1
restart_service
# Not with the ship lock (fd 8): a route daemon the command starts would hold it forever.
if [ "$route" = yes ] && [ -n "${ZK_ROUTE_CMD:-}" ]; then ( exec 8>&-; eval "$ZK_ROUTE_CMD" ) >/dev/null; fi

if wait_healthy "$expected"; then
  echo "deployed $env: sha $expected healthy on 127.0.0.1:$port ($health_body)"
  echo "DEPLOY_RESULT env=$env sha=$expected backup=$backup_file"
  exit 0
fi

echo "ERROR: $env did not become healthy with sha $expected within ${HEALTH_WAIT_SECONDS}s (last: $health_body)" >&2
if [ "$had_current" = no ]; then
  echo "ERROR: there was no previous binary to roll back to; $env is down." >&2
  exit 1
fi
if swap_back; then
  echo "ROLLED BACK $env to sha $running_sha, healthy again. The failed build is kept as $prev." >&2
else
  echo "ERROR: rollback to sha ${running_sha:-?} is NOT healthy either ($health_body). Check: journalctl --user -u $name.service" >&2
fi
echo "Pre-deploy database backup: $backup_file (restore by hand only if data is damaged)." >&2
exit 1
