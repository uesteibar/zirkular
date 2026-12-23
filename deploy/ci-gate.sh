# Is CI green for what ship.sh is about to ship? CI runs `just verify` on GitHub; this host does not
# run the tests again. Sourced by ship.sh, which has `refuse`. Anything but a clear yes refuses.
# fd 8 is the ship lock: closed for every child, so killing a waiting ship frees it.

CI_WORKFLOW=ci.yml
# What ci.yml's `paths-ignore` lists: a commit that changes only these gets no run.
CI_IGNORED=(android desktop relay site)
CI_WAIT_SECONDS="${ZK_CI_WAIT:-1800}"            # for a run that is queued or in progress
CI_APPEAR_SECONDS="${ZK_CI_APPEAR_WAIT:-60}"     # for GitHub to list the run of a fresh push
CI_POLL_SECONDS="${ZK_CI_POLL:-20}"

# The runs of one commit (push and pull_request each make one). Sets ci_url and ci_state: green
# (none failed, one succeeded), red, running or none.
ci_state_of() { # ci_state_of <full sha>
  local runs status conclusion url green="" running="" other=""
  runs=$(timeout 60 gh run list --workflow "$CI_WORKFLOW" --commit "$1" --limit 100 \
    --json status,conclusion,url --jq '.[] | "\(.status) \(.conclusion | if . == null or . == "" then "-" else . end) \(.url)"' 8>&-) \
    || refuse "cannot ask GitHub for the CI runs of ${1:0:8} (\`gh run list\` failed)."
  ci_state=none ci_url=""
  while read -r status conclusion url; do
    case "$status $conclusion" in
      " ") ;; # no runs at all
      "completed success") green=$url ;;
      "completed skipped" | "completed neutral") other=$url ;;
      completed\ *) ci_state=red ci_url="$url ($conclusion)"; return ;;
      *) running=$url ;;
    esac
  done <<<"$runs"
  if [ -n "$running" ]; then ci_state=running ci_url=$running
  elif [ -n "$green" ]; then ci_state=green ci_url=$green
  elif [ -n "$other" ]; then ci_state=red ci_url="$other (no verify run succeeded)"
  fi
}

# Returns when CI passed <head>, waiting for a run that is not done. A commit without a run is
# judged by its newest ancestor with one, among those that differ from it only in CI_IGNORED.
require_green_ci() { # require_green_ci <full sha of head>
  local head=$1 sha judged dir said="" excluded=()
  for dir in "${CI_IGNORED[@]}"; do excluded+=(":(exclude,top)$dir"); done
  local appear=$((SECONDS + CI_APPEAR_SECONDS)) deadline=$((SECONDS + CI_WAIT_SECONDS))
  while :; do
    judged="" ci_state=none
    for sha in $(git rev-list --first-parent --max-count=50 "$head" 8>&-); do
      git diff --quiet "$sha" "$head" -- ':/' "${excluded[@]}" 8>&- || continue
      ci_state_of "$sha"
      [ "$ci_state" = none ] || { judged=$sha; break; }
    done
    case "$ci_state" in
      green)
        echo "CI verify passed on ${judged:0:8}: $ci_url"
        return
        ;;
      red) refuse "CI verify did not pass on ${judged:0:8}: $ci_url" ;;
      running)
        [ "$SECONDS" -lt "$deadline" ] \
          || refuse "CI verify on ${judged:0:8} is still running after ${CI_WAIT_SECONDS}s: $ci_url. Run \`just ship\` again when it is done."
        [ "$said" = "$ci_url" ] \
          || echo "waiting for CI verify on ${judged:0:8}, at most ${CI_WAIT_SECONDS}s: $ci_url" >&2
        said=$ci_url
        ;;
      none)
        [ "$SECONDS" -lt "$appear" ] \
          || refuse "no CI verify run for ${head:0:8}, nor for an ancestor that differs from it only in: ${CI_IGNORED[*]}."
        [ "$said" = none ] || echo "waiting for CI to list a verify run for ${head:0:8}" >&2
        said=none
        ;;
    esac
    sleep "$CI_POLL_SECONDS" 8>&-
  done
}
