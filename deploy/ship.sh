#!/usr/bin/env bash
# The only path to prod: guards -> green CI -> download the build CI published -> rehearse on pre
# -> deploy prod -> summary. Nothing is compiled here: prod runs the bytes everybody else downloads.
#   deploy/ship.sh                       (what `just ship` runs)
# To rehearse the scripts themselves without touching prod:
#   ZK_SHIP_TARGET=test ZK_SHIP_SKIP_GUARDS=1 deploy/ship.sh
# That one asks GitHub nothing: it builds the checkout and deploys that. ZK_SHIP_SKIP_GUARDS is
# ignored when the target is prod. The CI check (ci-gate.sh) is a guard: the tests run on GitHub,
# not on this host.
# One ship or rollback at a time on this host (lock_ship in lib.sh): a second ship waits, then runs
# its guards, and does nothing when the target already runs the build of its HEAD. fd 8 is the lock:
# closed for whatever may leave a process behind, inherited by pre-reset.sh and deploy.sh, so a
# deploy that outlives a killed ship still holds it.
set -euo pipefail
cd "$(dirname "$0")/.."
ZK_SKIP_DEPLOY_ENV=1
. deploy/lib.sh
. deploy/ci-gate.sh

target="${ZK_SHIP_TARGET:-prod}"
rehearsal="pre"

# The release CI publishes main's builds to (deploy/publish.sh), and the one this host runs.
BUILDS_TAG=server-builds
PLATFORM=linux-x86_64
BY_HAND="To deploy without GitHub: docs/deploy.md, \"Without GitHub\"."

refuse() { echo "ship refused: $1" >&2; exit 1; }

# The build CI published for <commit>, checked, as $work/zirkular. Anything wrong refuses.
fetch_build() { # fetch_build <full sha>
  local commit=$1 sha=${1:0:8} assets meta="$work/build.json" name sum unpacked says
  assets=$(timeout 60 gh release view "$BUILDS_TAG" --json assets --jq '.assets[].name' 8>&-) \
    || refuse "cannot ask GitHub for the builds (\`gh release view $BUILDS_TAG\` failed). $BY_HAND"
  grep -qx "$commit.json" <<<"$assets" \
    || refuse "no published build for $sha: $BUILDS_TAG keeps the newest 20 builds of main only."
  download "$commit.json" "$meta"
  read -r name sum unpacked < <(jq -er --arg platform "$PLATFORM" \
    '.binaries[$platform] | "\(.url | split("/") | last) \(.sha256) \(.unpacked_sha256)"' "$meta") \
    || refuse "$commit.json names no $PLATFORM binary."
  download "$name" "$work/zirkular.gz"
  has_sha256 "$work/zirkular.gz" "$sum" || refuse "the sha256 of $name is not the one in $commit.json."
  gzip -dc "$work/zirkular.gz" >"$work/zirkular" || refuse "cannot unpack $name."
  has_sha256 "$work/zirkular" "$unpacked" \
    || refuse "the unpacked_sha256 in $commit.json is not that of the binary in $name."
  chmod 755 "$work/zirkular"
  says=$("$work/zirkular" version 8>&-) || refuse "the binary in $name does not run here."
  [ "$says" = "$sha" ] || refuse "the binary in $name says it is '$says', not $sha."
  echo "build of $sha: downloaded and checked"
}

download() { # download <asset> <file>
  timeout 600 gh release download "$BUILDS_TAG" -p "$1" -O "$2" 8>&- \
    || refuse "cannot download $1 from GitHub. $BY_HAND"
}

has_sha256() { # has_sha256 <file> <sum>
  [ "$(sha256sum "$1" | cut -d' ' -f1)" = "$2" ]
}

load_env "$target"
lock_ship ship

guarded=no
if [ "$target" = prod ] || [ "${ZK_SHIP_SKIP_GUARDS:-}" != 1 ]; then guarded=yes; fi

if [ "$guarded" = yes ]; then
  branch=$(git rev-parse --abbrev-ref HEAD)
  [ "$branch" = main ] || refuse "on branch '$branch', ship only from main."
  [ -z "$(git status --porcelain 8>&-)" ] || refuse "the working tree is not clean (commit or stash first)."
  git fetch --quiet origin main 8>&- || refuse "cannot fetch origin/main. $BY_HAND"
  [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] \
    || refuse "HEAD ($(git rev-parse --short HEAD)) is not origin/main ($(git rev-parse --short origin/main)); push or pull first."
fi

# Exits when the target runs <sha> (8 digits, what a build says of itself) and the tree is clean.
nothing_to_ship() { # nothing_to_ship <sha> <what it is>
  if [ -z "$(git status --porcelain 8>&-)" ] && [ "$(running_health_sha)" = "$1" ]; then
    echo "nothing to ship: $target already runs $1 ($2)."
    exit 0
  fi
}
# Asked before CI: this answer needs no GitHub.
nothing_to_ship "$(git rev-parse --short=8 HEAD)" HEAD

# The folder of this ship, for what it downloads and logs.
work=""
trap '[ -z "$work" ] || rm -rf "${work:?}"' EXIT

if [ "$guarded" = yes ]; then
  checked=$(git rev-parse HEAD)
  require_green_ci "$checked"
  [ "$(git rev-parse HEAD)" = "$checked" ] && [ -z "$(git status --porcelain 8>&-)" ] \
    || refuse "the checkout changed while waiting for CI; run \`just ship\` again."
  # HEAD, or the ancestor that has the build because HEAD changes only what CI ignores.
  [ "$ci_commit" = "$checked" ] || nothing_to_ship "${ci_commit:0:8}" "the build of HEAD"
  work=$(mktemp -d)
  fetch_build "$ci_commit"
  binary=("$work/zirkular")
else
  work=$(mktemp -d)
  just build 8>&-
  binary=() # deploy.sh takes the checkout's build
fi

echo "== rehearsal on $rehearsal =="
deploy/pre-reset.sh
log="$work/deploy.log"
deploy/deploy.sh "$rehearsal" "${binary[@]}" | tee "$log"
rehearsal_out=$(cat "$log")
rehearsal_sha=$(sed -n 's/^DEPLOY_RESULT .*sha=\([^ ]*\) .*/\1/p' <<<"$rehearsal_out")

echo "== deploy $target =="
deploy/deploy.sh "$target" "${binary[@]}" | tee "$log"
out=$(cat "$log")
sha=$(sed -n 's/^DEPLOY_RESULT .*sha=\([^ ]*\) .*/\1/p' <<<"$out")
backup_file=$(sed -n 's/^DEPLOY_RESULT .*backup=\(.*\)$/\1/p' <<<"$out")

# Best effort: previews whose PR is now merged or closed go away. Never blocks a ship.
deploy/preview.sh prune 8>&- || echo "warning: previews-prune failed; run 'just previews-prune' by hand." >&2

echo "SHIPPED $target sha=$sha backup=$backup_file rehearsal=$rehearsal ok (sha $rehearsal_sha)"
