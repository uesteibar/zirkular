# Shared by deploy.sh, rollback.sh and ship.sh. Source it, then call `load_env <env>`.
#
# The environment table: one row per environment. `test` is a throwaway environment for
# rehearsing the scripts themselves: own port, own home, no public route, systemd unit generated.
#   env   name           port  home                                          backup route
#   prod  zirkular       7790  ~/.local/share/zirkular                       yes    yes
#   pre   zirkular-pre   7791  ~/.local/share/zirkular-pre                   no     yes
#   test  zirkular-test  7792  $ZK_TEST_HOME or ~/.local/share/zirkular-test yes    no

# Operator settings live outside the repo, in $ZK_DEPLOY_ENV (default
# ~/.config/zirkular/deploy.env), sourced if present:
#   ZK_ROUTE_CMD   optional command run after a prod or pre deploy to publish the port,
#                  with $name and $port set (for example a reverse proxy or tunnel route).
# Each service reads its public URL (ZIRKULAR_PUBLIC_URL) from ~/.config/zirkular/<name>.env.
ZK_DEPLOY_ENV="${ZK_DEPLOY_ENV:-$HOME/.config/zirkular/deploy.env}"
# shellcheck disable=SC1090
[ -f "$ZK_DEPLOY_ENV" ] && . "$ZK_DEPLOY_ENV"

HEALTH_WAIT_SECONDS="${ZK_HEALTH_WAIT:-20}"

load_env() {
  env="$1"
  backup=no route=no unit_file=""
  case "$env" in
    prod) name=zirkular;      port=7790; home="$HOME/.local/share/zirkular";     backup=yes route=yes ;;
    pre)  name=zirkular-pre;  port=7791; home="$HOME/.local/share/zirkular-pre";              route=yes ;;
    test) name=zirkular-test; port=7792; home="${ZK_TEST_HOME:-$HOME/.local/share/zirkular-test}"; backup=yes ;;
    *) echo "unknown environment: $env (prod|pre|test)" >&2; return 2 ;;
  esac
  [ "$env" = test ] || unit_file="deploy/$name.service"
  bin="$home/bin/zirkular"
  prev="$bin.prev"
  unit="$HOME/.config/systemd/user/$name.service"
  backups="$(dirname "$home")/$name-backups"
}

# The systemd unit: the tracked file, or a generated one for the throwaway environment.
install_unit() {
  mkdir -p "$(dirname "$unit")"
  if [ -n "$unit_file" ]; then
    install -m 644 "$unit_file" "$unit"
  else
    cat >"$unit" <<UNIT
[Unit]
Description=Zirkular $env (throwaway)

[Service]
Environment=ZIRKULAR_HOME=$home
ExecStart=$bin serve --port $port --bind 127.0.0.1
Restart=always
RestartSec=2

[Install]
WantedBy=default.target
UNIT
  fi
  systemctl --user daemon-reload
}

restart_service() {
  systemctl --user restart "$name.service"
}

# Poll /api/health until it answers 200 with the expected SHA, up to HEALTH_WAIT_SECONDS.
wait_healthy() {
  local expected="$1" deadline=$((SECONDS + HEALTH_WAIT_SECONDS)) body=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    if body=$(curl -sf --max-time 2 "http://127.0.0.1:$port/api/health" 2>/dev/null) \
      && grep -q "\"sha\":\"$expected\"" <<<"$body"; then
      health_body="$body"
      return 0
    fi
    sleep 0.5
  done
  health_body="${body:-no answer}"
  return 1
}

# Put the previous binary back as the current one (the current one becomes `.prev`), restart,
# and check health against the SHA of the binary now installed. Sets running_sha.
swap_back() {
  [ -f "$prev" ] || { echo "no $prev to go back to" >&2; return 1; }
  mv "$bin" "$bin.swap" && mv "$prev" "$bin" && mv "$bin.swap" "$prev"
  running_sha=$(ZIRKULAR_HOME="$home" "$bin" version)
  restart_service
  wait_healthy "$running_sha"
}

# Files kept beside the database, as bytes named by their hash. Two folders hold them: issue-files
# (the files of issues) and attachments (the pictures and demos of requests). Backups, previews and
# pre resets all handle the same list, so a new folder is added here once.
# Unfinished uploads (".tmp-*") are never worth copying.
FILE_DIRS=(issue-files attachments)

# Signs every phone out of a copy of prod, so a prod device token never works on pre or a preview,
# and drops every push subscription, so pre and previews never push to prod's phones and browsers.
# A prod that predates devices (migration 23) or push (migration 26) has no such table yet; the copy
# then has none to empty.
drop_devices() {
  local table
  for table in push_subscriptions devices; do
    if [ "$(sqlite3 "$1" "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = '$table';")" = 1 ]; then
      sqlite3 "$1" "DELETE FROM $table;"
    fi
  done
}

# A private copy of every files folder, never a link: the copy's own sweep must not be able to
# delete the source's files. Each old copy is replaced whole, so the new one holds exactly what the
# source holds.
copy_file_dirs() {
  local dir src dest
  for dir in "${FILE_DIRS[@]}"; do
    src="$1/$dir" dest="$2/$dir"
    rm -rf "$dest.new"
    if [ -d "$src" ]; then
      cp -a "$src" "$dest.new"
      find "$dest.new" -name '.tmp-*' -type f -delete
    else
      mkdir -p "$dest.new"
    fi
    rm -rf "$dest"
    mv "$dest.new" "$dest"
  done
}

# A backup of the files next to a database backup: $2 is the backup's path without ".db", and each
# folder lands in <$2>.<folder>. A file is never rewritten once it exists, so hard links keep the
# backup whole at no cost in space, even when a sweep later deletes the original. Falls back to a
# copy when the backup is on another filesystem. A folder that does not exist yet has no backup.
backup_file_dirs() {
  local dir src dest
  for dir in "${FILE_DIRS[@]}"; do
    src="$1/$dir" dest="$2.$dir"
    [ -d "$src" ] || continue
    rm -rf "$dest"
    cp -al "$src" "$dest" 2>/dev/null || { rm -rf "$dest"; cp -a "$src" "$dest"; }
    find "$dest" -name '.tmp-*' -type f -delete
  done
  # The VAPID key: without it every phone and browser must subscribe again after a restore.
  if [ -f "$1/push-vapid.key" ]; then
    cp -p "$1/push-vapid.key" "$2.push-vapid.key"
  fi
}

# Keeps the newest $2 database backups in $1 and removes the older ones with their files.
prune_backups() {
  local dir="$1" keep="$2" old files
  ls -1t "$dir"/*.db | tail -n +"$((keep + 1))" | while read -r old; do
    rm -rf -- "$old"
    for files in "${FILE_DIRS[@]}"; do rm -rf -- "${old%.db}.$files"; done
    rm -f -- "${old%.db}.push-vapid.key"
  done
}
