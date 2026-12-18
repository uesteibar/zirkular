# Shared by preview.sh. Source deploy/lib.sh first (settings, wait_healthy, swap_back), then this.
#
# A preview is one running Zirkular per PR (or branch) with its own copy of prod data, its own
# port and its own route. Layout, under ~/.local/share/zirkular-previews/ (the only root):
#   <key>/home/         ZIRKULAR_HOME of the instance (database)
#   <key>/bin/          zirkular, zirkular.prev
#   <key>/src/          detached git worktree, for builds from an argument
#   <key>/meta.env      branch, sha, commit, stamp, port, url, created, updated
#   <key>/unit.env      environment of the systemd unit (written by preview.sh)
#   .target/            cargo target dir shared by every preview
#   .lock               held for the whole of a preview, preview-rm or prune
#
# Operator settings (in $ZK_DEPLOY_ENV, see lib.sh), each run with `eval`, $name (zirkular-<key>)
# and $port in scope:
#   ZK_PREVIEW_ROUTE_CMD    after a deploy: publish the port
#   ZK_PREVIEW_UNROUTE_CMD  on removal ($name only)
#   ZK_PREVIEW_URL_CMD      prints the public URL; becomes ZIRKULAR_PUBLIC_URL of the instance
#   ZK_PREVIEW_MAX          most instances at once (default 8)

PREVIEW_ROOT="$HOME/.local/share/zirkular-previews"
PREVIEW_PORT_MIN=7800
PREVIEW_PORT_MAX=7899
PREVIEW_MAX="${ZK_PREVIEW_MAX:-8}"
PREVIEW_KEY_RE='^(pr-[0-9]+|br-[a-z0-9-]{1,24})$'
PREVIEW_UNIT_PREFIX="zirkular-preview@"
PREVIEW_UNIT_DIR="$HOME/.config/systemd/user"
PREVIEW_GH_TIMEOUT="${ZK_GH_TIMEOUT:-20}"
PREVIEW_LOCK_INFO="$PREVIEW_ROOT/.lock.info"

die() { echo "ERROR: $*" >&2; exit "${die_code:-1}"; }
warn() { echo "warning: $*" >&2; }

# gh is optional: every caller treats a failure as "unknown".
gh_q() { timeout "$PREVIEW_GH_TIMEOUT" gh "$@" 2>/dev/null </dev/null; }

# lowercase, [a-z0-9-], at most 24 chars
slugify() {
  local s
  s=$(printf '%s' "${1,,}" | tr -c 'a-z0-9' '-' | tr -s '-')
  s=${s#-}; s=${s:0:24}; s=${s%-}
  printf '%s' "${s:-branch}"
}

# A bare number means the preview of that PR. Prints the key, or fails if it cannot be a preview.
normalize_key() {
  local k=$1
  [[ $k =~ ^[0-9]+$ ]] && k="pr-$k"
  [[ $k =~ $PREVIEW_KEY_RE ]] || return 1
  printf '%s' "$k"
}

instance_dir() { printf '%s/%s' "$PREVIEW_ROOT" "$1"; }

# Sets the per-instance variables the lib.sh helpers (swap_back, wait_healthy) read.
load_preview() {
  key="$1"
  name="zirkular-$key"
  svc="$PREVIEW_UNIT_PREFIX$key.service"
  pdir=$(instance_dir "$key")
  home="$pdir/home"
  bin="$pdir/bin/zirkular"
  prev="$bin.prev"
  src="$pdir/src"
  port=""
  load_meta "$key"
  [ -z "$m_port" ] || port="$m_port"
}

restart_service() { systemctl --user restart "$svc"; }

# Read meta.env into m_<field>; all empty when the instance has none.
load_meta() {
  local f="$(instance_dir "$1")/meta.env" k v
  m_branch="" m_sha="" m_commit="" m_stamp="" m_port="" m_url="" m_created="" m_updated=""
  [ -f "$f" ] || return 0
  while IFS='=' read -r k v; do
    case "$k" in
      branch|sha|commit|stamp|port|url|created|updated) eval "m_$k=$v" ;;
    esac
  done <"$f"
}

write_meta() {
  local f="$pdir/meta.env"
  {
    printf 'branch=%q\n' "$1"
    printf 'sha=%q\n' "$2"
    printf 'commit=%q\n' "$3"
    printf 'stamp=%q\n' "$4"
    printf 'port=%q\n' "$port"
    printf 'url=%q\n' "$5"
    printf 'created=%q\n' "$6"
    printf 'updated=%q\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  } >"$f.new"
  mv "$f.new" "$f"
}

list_keys() {
  local d k
  for d in "$PREVIEW_ROOT"/*/; do
    [ -d "$d" ] || continue
    k=${d%/}; k=${k##*/}
    [[ $k =~ $PREVIEW_KEY_RE ]] && printf '%s\n' "$k"
  done
  return 0
}

# Lowest port in range that nothing listens on and no other preview owns.
allocate_port() {
  local used p k
  used=" $(ss -Htln 2>/dev/null | awk '{n=split($4,a,":"); print a[n]}' | tr '\n' ' ') "
  for k in $(list_keys); do
    used+="$(sed -n 's/^port=//p' "$(instance_dir "$k")/meta.env" 2>/dev/null | tr '\n' ' ') "
  done
  for ((p = PREVIEW_PORT_MIN; p <= PREVIEW_PORT_MAX; p++)); do
    case "$used" in *" $p "*) continue ;; esac
    printf '%s' "$p"
    return 0
  done
  return 1
}

# Number of the open PR whose head is this branch; fails when there is none or gh fails.
open_pr_for_branch() {
  local n
  n=$(gh_q pr list --head "$1" --state open --json number --jq '.[0].number') || return 1
  [[ $n =~ ^[0-9]+$ ]] || return 1
  printf '%s' "$n"
}

# open | merged | closed | none | ?   ($2: branch, for br- keys)
pr_state() {
  local key=$1 branch=${2:-} out
  case "$key" in
    pr-*) out=$(gh_q pr view "${key#pr-}" --json state --jq .state) || { echo '?'; return 0; } ;;
    *)
      [ -n "$branch" ] || { echo '?'; return 0; }
      out=$(gh_q pr list --head "$branch" --state all --json state --jq '.[].state') || { echo '?'; return 0; }
      ;;
  esac
  out=${out,,}
  if [ -z "$out" ]; then echo none
  elif grep -qx open <<<"$out"; then echo open
  else
    out=$(head -n1 <<<"$out")
    case "$out" in merged|closed) echo "$out" ;; *) echo '?' ;; esac
  fi
}

# Keys whose PR is merged or closed, one per line. Unknown (gh failed) is never a candidate.
prune_candidates() {
  local k st
  for k in $(list_keys); do
    load_meta "$k"
    st=$(pr_state "$k" "$m_branch")
    case "$st" in merged|closed) printf '%s\n' "$k" ;; esac
  done
}

# Run an operator hook with $name and $port in scope. Prints what it prints.
run_hook() {
  local cmd=$1
  ( export name port; eval "$cmd" ) </dev/null
}

# One instance at a time: previews, removals and prunes share the build tree and the port table.
acquire_lock() {
  local label=$1 wait=${2:-}
  mkdir -p "$PREVIEW_ROOT"
  exec 9>"$PREVIEW_ROOT/.lock"
  if ! flock -n 9; then
    echo "waiting for another preview operation: $(cat "$PREVIEW_LOCK_INFO" 2>/dev/null || echo unknown)" >&2
    if [ -n "$wait" ]; then
      flock -w "$wait" 9 || return 1
    else
      flock 9
    fi
  fi
  echo "$label (pid $$)" >"$PREVIEW_LOCK_INFO"
}

# Stop it, unroute it, remove its data, binaries and build checkout. Safe to run twice.
# Needs the repo as the current directory (for `git worktree remove`).
remove_instance() {
  local key=$1 dir
  dir=$(instance_dir "$key")
  load_preview "$key"
  if [ ! -d "$dir" ]; then
    systemctl --user disable --now "$svc" >/dev/null 2>&1 || true
    echo "$key: not found, nothing to remove"
    return 0
  fi
  systemctl --user disable --now "$svc" >/dev/null 2>&1 || true
  systemctl --user reset-failed "$svc" >/dev/null 2>&1 || true
  if [ -n "${ZK_PREVIEW_UNROUTE_CMD:-}" ]; then
    run_hook "$ZK_PREVIEW_UNROUTE_CMD" >/dev/null || warn "unroute command failed for $name; remove its route by hand"
  fi
  if [ -e "$src/.git" ]; then
    git worktree remove --force "$src" >/dev/null 2>&1 || rm -rf "$src"
  fi
  rm -rf "$dir"
  git worktree prune >/dev/null 2>&1 || true
  echo "removed $key"
}

# Same hash for the same source: HEAD, plus uncommitted and untracked changes.
tree_stamp() {
  ( cd "$1"
    git rev-parse HEAD
    git diff HEAD --binary
    git ls-files -o --exclude-standard -z | xargs -0 -r sha256sum
  ) | sha256sum | cut -d' ' -f1
}
