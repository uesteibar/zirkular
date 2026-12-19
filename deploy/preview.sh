#!/usr/bin/env bash
# Per-PR preview instances on this host (systemd user units, one template). See deploy/preview-lib.sh.
#   deploy/preview.sh up [--fresh] [<pr-number|branch>]   build, create or redeploy, print the URL
#   deploy/preview.sh list                                every instance
#   deploy/preview.sh rm <key|pr-number>...               stop and remove
#   deploy/preview.sh prune [--dry-run]                   remove instances whose PR is merged or closed
set -euo pipefail
cd "$(dirname "$0")/.."
. deploy/lib.sh
. deploy/preview-lib.sh

usage() {
  echo "usage: preview.sh up [--fresh] [<pr-number|branch>] | list | rm <key|pr-number>... | prune [--dry-run]" >&2
  exit 2
}

# The current build of the preview, for arg-less runs and for arg runs alike, lands here.
export CARGO_TARGET_DIR="$PREVIEW_ROOT/.target"

# The EXIT trap runs after cmd_up's locals are gone, so the state it reads lives at script scope.
created_new=no
key=""

hint_fresh() {
  echo "the data was migrated by an older build of this branch; rerun with --fresh: just preview --fresh $1" >&2
}

# Web dependencies are reinstalled only when package-lock.json changed.
default_build() {
  ( cd web
    local lock_hash
    lock_hash=$(sha256sum package-lock.json | cut -d' ' -f1)
    if [ ! -d node_modules ] || [ "$(cat node_modules/.zk-preview-lock 2>/dev/null)" != "$lock_hash" ]; then
      npm ci --no-audit --no-fund
      echo "$lock_hash" >node_modules/.zk-preview-lock
    fi
    npm run build )
  cargo build --release
}

# The prod database, as lib.sh names it. Read only (its attached files are too: they are copied, never linked).
prod_db() { ( load_env prod && printf '%s/zirkular.db' "$home" ); }

# A consistent snapshot of prod, without the credentials that only work on prod's origin
# (sessions, tokens, codes and devices).
# Humans keep their password hash. Written beside the target and moved in when complete.
copy_prod_data() {
  local src_db dest="$home/zirkular.db" tmp="$home/zirkular.db.new"
  src_db=$(prod_db)
  [ -f "$src_db" ] || die "no prod database at $src_db to copy"
  mkdir -p "$home"
  rm -f "$tmp" "$tmp-wal" "$tmp-shm"
  sqlite3 "$src_db" ".backup '$tmp'"
  sqlite3 "$tmp" "DELETE FROM sessions; DELETE FROM tokens; DELETE FROM codes;"
  drop_devices "$tmp"
  rm -f "$dest" "$dest-wal" "$dest-shm"
  mv "$tmp" "$dest"
  rm -f "$tmp-wal" "$tmp-shm"
  copy_file_dirs "$(dirname "$src_db")" "$home"
}

# Sets mode (current|pr|branch), key, branch, pr (may be empty), commit (arg modes).
resolve_target() {
  local arg=${1:-} info head_oid pr_now
  mode=current commit="" pr=""
  if [[ $arg =~ ^[0-9]+$ ]]; then
    mode=pr pr=$arg
    info=$(gh_q pr view "$pr" --json headRefName,headRefOid,state --jq '[.headRefName,.headRefOid,.state]|@tsv') \
      || die "cannot read PR #$pr (is gh installed and logged in?)"
    IFS=$'\t' read -r branch head_oid pr_now <<<"$info"
    [ -n "$branch" ] || die "PR #$pr has no head branch"
    case "${pr_now,,}" in merged|closed) warn "PR #$pr is ${pr_now,,}; previews-prune will remove this preview" ;; esac
    key="pr-$pr"
    git fetch -q origin "refs/pull/$pr/head" || die "cannot fetch the head of PR #$pr from origin"
    commit=$(git rev-parse "FETCH_HEAD^{commit}")
    return 0
  fi
  if [ -n "$arg" ]; then
    mode=branch branch=$arg
    git check-ref-format --branch "$branch" >/dev/null 2>&1 || die "not a branch name: $branch"
    if commit=$(git rev-parse -q --verify "refs/heads/$branch^{commit}"); then
      :
    else
      git fetch -q origin "refs/heads/$branch" 2>/dev/null || die "no branch $branch, locally or on origin"
      commit=$(git rev-parse "FETCH_HEAD^{commit}")
    fi
  else
    branch=$(git rev-parse --abbrev-ref HEAD)
    [ "$branch" != HEAD ] || die "detached HEAD: pass a PR number or a branch"
  fi
  if pr=$(open_pr_for_branch "$branch"); then key="pr-$pr"; else pr=""; key="br-$(slugify "$branch")"; fi
}

check_capacity() {
  local count candidates
  count=$(list_keys | wc -l)
  [ "$count" -lt "$PREVIEW_MAX" ] && return 0
  candidates=$(prune_candidates | tr '\n' ' ')
  {
    echo "ERROR: $count preview instances already exist (ZK_PREVIEW_MAX=$PREVIEW_MAX); not creating $key."
    if [ -n "${candidates// /}" ]; then
      echo "Merged or closed, so 'just previews-prune' would remove: $candidates"
    else
      echo "None has a merged or closed PR. Remove one with 'just preview-rm <key>' (see 'just previews')."
    fi
  } >&2
  exit 1
}

# Public URL for this instance: the operator command, else the local address.
resolve_url() {
  local u=""
  if [ -n "${ZK_PREVIEW_URL_CMD:-}" ]; then
    u=$(run_hook "$ZK_PREVIEW_URL_CMD" 2>/dev/null | head -n1 | tr -d '[:space:]') || u=""
    if ! [[ $u =~ ^https?://[^\"\'\\\$[:space:]]+$ ]]; then
      warn "ZK_PREVIEW_URL_CMD gave no usable URL for $name; using the local address"
      u=""
    fi
  fi
  printf '%s' "${u:-http://127.0.0.1:$port}"
}

cmd_up() {
  local fresh=no target="" a
  for a in "$@"; do
    case "$a" in
      --fresh) fresh=yes ;;
      -*) usage ;;
      *) [ -z "$target" ] || usage; target=$a ;;
    esac
  done
  for tool in git sqlite3 flock; do command -v "$tool" >/dev/null || die "$tool is required"; done

  local repo mode branch pr commit existing=no
  repo=$(pwd)
  resolve_target "$target"
  local hint_target=${target:-${pr:-$branch}}

  acquire_lock "preview $key"
  load_preview "$key"
  [ -d "$pdir" ] && [ -f "$pdir/meta.env" ] && existing=yes
  if [ "$existing" = yes ] && [ "$mode" != pr ] && [ -n "$m_branch" ] && [ "$m_branch" != "$branch" ] && [[ $key == br-* ]]; then
    die "$key already belongs to branch $m_branch (names collide after shortening); remove it first: just preview-rm $key"
  fi
  if [ "$existing" = no ]; then
    check_capacity
    rm -rf "$pdir"
    port=$(allocate_port) || die "no free port in $PREVIEW_PORT_MIN..$PREVIEW_PORT_MAX"
    created_new=yes
  fi
  mkdir -p "$pdir/bin" "$home" "$CARGO_TARGET_DIR"

  failed_new_cleanup() {
    local rc=$?
    if [ "$rc" -ne 0 ] && [ "$created_new" = yes ]; then
      trap - EXIT
      echo "ERROR: the first deploy of $key failed; removing the half-made instance." >&2
      ( set +e; remove_instance "$key" >&2 )
    fi
    return "$rc"
  }
  trap failed_new_cleanup EXIT

  # Source tree: the caller's checkout as it is, or a clean detached worktree.
  local srcdir
  if [ "$mode" = current ]; then
    srcdir=$repo
  else
    srcdir=$src
    if [ -e "$src/.git" ]; then
      git -C "$src" checkout -q -f --detach "$commit"
    else
      rm -rf "$src"
      git worktree add -q --detach "$src" "$commit"
    fi
  fi

  local stamp new_bin built=no t0
  stamp=$(tree_stamp "$srcdir")
  if [ "$existing" = yes ] && [ "$m_stamp" = "$stamp" ] && [ -x "$bin" ]; then
    echo "$key: source unchanged since the last deploy, not rebuilding"
    new_bin=$bin
  else
    echo "building $key from $srcdir (other previews wait for this one)"
    t0=$SECONDS
    if [ -n "${ZK_PREVIEW_BUILD_CMD:-}" ]; then
      ( cd "$srcdir" && eval "$ZK_PREVIEW_BUILD_CMD" )
    else
      ( cd "$srcdir" && default_build )
    fi
    new_bin="$CARGO_TARGET_DIR/release/zirkular"
    [ -x "$new_bin" ] || die "the build left no $new_bin"
    built=yes
    echo "built $key in $((SECONDS - t0))s"
  fi
  local expected
  expected=$("$new_bin" version)

  # Data: a copy of prod on first creation or --fresh, else untouched.
  if [ "$existing" = no ] || [ "$fresh" = yes ]; then
    systemctl --user stop "$svc" >/dev/null 2>&1 || true
    copy_prod_data
    echo "data: copied from prod into $home"
  fi

  # Binary, keeping the previous one for rollback.
  local had_current=no
  if [ "$built" = yes ]; then
    if [ -f "$bin" ]; then
      had_current=yes
      cp -p "$bin" "$bin.prev.new" && mv "$bin.prev.new" "$prev"
    fi
    install -m 755 "$new_bin" "$bin.new"
    mv "$bin.new" "$bin"
  else
    had_current=yes
  fi
  if ! ZIRKULAR_HOME="$home" "$bin" init >/dev/null; then
    echo "ERROR: $key: init failed with the new binary." >&2
    [ "$created_new" = no ] || exit 1
    hint_fresh "$hint_target"
    if [ "$built" = yes ] && [ "$had_current" = yes ] && [ -f "$prev" ]; then
      if swap_back; then
        echo "ROLLED BACK $key to sha $running_sha, healthy again. The failed build is kept as $prev." >&2
      else
        echo "ERROR: rollback to sha ${running_sha:-?} is NOT healthy either ($health_body). Check: journalctl --user -u $svc" >&2
      fi
    else
      echo "ERROR: $key has no previous binary to roll back to." >&2
    fi
    exit 1
  fi

  local url
  url=$(resolve_url)
  {
    printf 'ZIRKULAR_HOME=%s\n' "$home"
    printf 'ZIRKULAR_PORT=%s\n' "$port"
    printf 'ZIRKULAR_PUBLIC_URL="%s"\n' "$url"
  } >"$pdir/unit.env"
  mkdir -p "$PREVIEW_UNIT_DIR"
  install -m 644 "deploy/${PREVIEW_UNIT_PREFIX}.service" "$PREVIEW_UNIT_DIR/${PREVIEW_UNIT_PREFIX}.service"
  systemctl --user daemon-reload
  systemctl --user enable "$svc" >/dev/null 2>&1
  restart_service
  local route_failed=no
  if [ -n "${ZK_PREVIEW_ROUTE_CMD:-}" ]; then
    run_hook "$ZK_PREVIEW_ROUTE_CMD" >/dev/null || { route_failed=yes; warn "route command failed for $name"; }
  fi

  if wait_healthy "$expected"; then
    local created=${m_created:-$(date -u +%Y-%m-%dT%H:%M:%SZ)}
    write_meta "$branch" "$expected" "${commit:-$(git -C "$srcdir" rev-parse HEAD)}" "$stamp" "$url" "$created"
    created_new=no
    echo "preview $key (branch $branch)"
    echo "  url:  $url"
    echo "  sha:  $expected"
    echo "  port: $port"
    echo "  data: $home"
    echo "PREVIEW_RESULT key=$key sha=$expected port=$port url=$url"
    [ "$route_failed" = no ] || { echo "ERROR: the instance is healthy on 127.0.0.1:$port but its route command failed." >&2; exit 1; }
    return 0
  fi

  echo "ERROR: $key did not become healthy with sha $expected within ${HEALTH_WAIT_SECONDS}s (last: $health_body)" >&2
  if [ "$created_new" = yes ]; then
    echo "ERROR: $key is new, so there is nothing to roll back to." >&2
    exit 1
  fi
  echo "if the data was migrated by an older build of this branch, rerun with --fresh: just preview --fresh $hint_target" >&2
  if [ "$built" = no ] || [ "$had_current" = no ]; then
    echo "ERROR: $key is down with the binary it already had. Check: journalctl --user -u $svc" >&2
    exit 1
  fi
  if swap_back; then
    echo "ROLLED BACK $key to sha $running_sha, healthy again. The failed build is kept as $prev." >&2
  else
    echo "ERROR: rollback to sha ${running_sha:-?} is NOT healthy either ($health_body). Check: journalctl --user -u $svc" >&2
  fi
  exit 1
}

cmd_list() {
  local k rows="" st run size
  while IFS= read -r k; do
    load_meta "$k"
    st=$(pr_state "$k" "$m_branch")
    if systemctl --user is-active --quiet "$PREVIEW_UNIT_PREFIX$k.service" 2>/dev/null; then run=running; else run=stopped; fi
    size=$(du -sh "$(instance_dir "$k")" 2>/dev/null | cut -f1)
    rows+="$k"$'\t'"${m_branch:--}"$'\t'"${m_sha:--}"$'\t'"${m_port:--}"$'\t'"$run"$'\t'"$st"$'\t'"${size:--}"$'\t'"${m_url:--}"$'\n'
  done < <(list_keys)
  if [ -z "$rows" ]; then echo "no previews"; return 0; fi
  { printf 'KEY\tBRANCH\tSHA\tPORT\tRUN\tPR\tSIZE\tURL\n'; printf '%s' "$rows"; } \
    | if command -v column >/dev/null; then column -t -s $'\t'; else cat; fi
}

cmd_rm() {
  [ "$#" -gt 0 ] || usage
  local a k keys=()
  for a in "$@"; do
    k=$(normalize_key "$a") || die_code=2 die "$a is not a preview (previews are pr-<number> or br-<name>)"
    keys+=("$k")
  done
  acquire_lock "preview-rm ${keys[*]}"
  for k in "${keys[@]}"; do remove_instance "$k"; done
}

# Best effort: never fails the caller.
cmd_prune() {
  local dry=no a k
  for a in "$@"; do
    case "$a" in --dry-run) dry=yes ;; *) usage ;; esac
  done
  if ! acquire_lock "previews-prune" 30; then
    warn "previews-prune skipped: another preview operation holds the lock"
    return 0
  fi
  local found=0
  while IFS= read -r k; do
    [ -n "$k" ] || continue
    found=1
    if [ "$dry" = yes ]; then
      echo "would remove $k"
    else
      ( remove_instance "$k" ) || warn "could not remove $k"
    fi
  done < <(prune_candidates || true)
  [ "$found" = 1 ] || echo "no previews to prune"
  return 0
}

[ "$#" -gt 0 ] || usage
sub=$1; shift
case "$sub" in
  up) cmd_up "$@" ;;
  list) cmd_list ;;
  rm) cmd_rm "$@" ;;
  prune) cmd_prune "$@" ;;
  *) usage ;;
esac
