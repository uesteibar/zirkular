#!/usr/bin/env bash
# Publishes the server that CI built: the binaries, the Docker image and the channel files that say
# where they are; and the Android app's APK (docs/deploy.md, "Builds and releases"). Tests: test_publish.sh.
#
#   publish.sh check-tag <tag> <commit>   may this tag release this commit? prints version=1.2.3
#   publish.sh main <dist>                publish a build of main
#   publish.sh release <dist>             publish release VERSION
#   publish.sh android <apk>              publish release VERSION of the Android app
#
# <dist> holds amd64/zirkular and arm64/zirkular. `main` and `release` read SHA (the full commit),
# NUMBER (its commit count), BUILT_AT, GITHUB_REPOSITORY and GH_TOKEN, and want a docker that can
# push both platforms and is signed in to ghcr.io. A release wants its entry in changelog.json.
# `android` reads SHA, GITHUB_REPOSITORY and GH_TOKEN, and wants its entry in android/changelog.json.
set -euo pipefail
cd "$(dirname "$0")/.."

# The fixed release that holds main.json, release.json, android.json and the binaries of main.
BUILDS_TAG=server-builds
KEPT_MAIN_BUILDS=20
PLATFORMS=linux/amd64,linux/arm64
declare -A ASSET_ARCH=([amd64]=x86_64 [arm64]=aarch64) # docker's name of an arch, then ours
NUMBER_SHAPE='(0|[1-9][0-9]*)'
VERSION_SHAPE="$NUMBER_SHAPE\.$NUMBER_SHAPE\.$NUMBER_SHAPE"

fail() {
  echo "::error::$1" >&2
  exit 1
}

check_tag() { # check_tag <tag> <commit>
  local tag=$1 sha
  [[ $tag =~ ^server-v($VERSION_SHAPE)$ ]] || fail "The tag must look like server-v1.2.3, got $tag"
  local version=${BASH_REMATCH[1]}
  sha=$(git rev-parse --verify "$2^{commit}")
  git merge-base --is-ancestor "$sha" origin/main || fail "${sha:0:8} is not on main: $tag releases nothing"
  # shellcheck source=ci-gate.sh
  . deploy/ci-gate.sh
  refuse() { fail "$1"; }
  require_green_ci "$sha" >&2
  # The workflow checks the tag out, so this is the changelog that the release would carry.
  tools/changelog.sh notes changelog.json "$version" >/dev/null
  echo "version=$version"
}

url_of() { # url_of <release tag> <asset>
  echo "https://github.com/$GITHUB_REPOSITORY/releases/download/$1/$2"
}

# prepare <name prefix>: the two gzipped binaries in $work, named <prefix>-linux-<arch>.gz.
prepare() {
  local arch
  for arch in "${!ASSET_ARCH[@]}"; do
    [ -s "$dist/$arch/zirkular" ] || fail "no binary at $dist/$arch/zirkular"
    gzip -n -9 -c "$dist/$arch/zirkular" >"$work/$1-linux-${ASSET_ARCH[$arch]}.gz"
  done
}

# build_image <version> <tag>...: pushes one image of both binaries, prints its reference by digest.
# Nothing is compiled: the Dockerfile's `binary` stage is replaced by the published binaries.
build_image() {
  local version=$1 tags=() tag
  shift
  for tag in "$@"; do tags+=(--tag "$image:$tag"); done
  docker buildx build --platform "$PLATFORMS" --provenance=false --push \
    --build-context "binary=$dist" \
    --build-arg "ZIRKULAR_BUILD_SHA=$SHA" --build-arg "ZIRKULAR_BUILD_VERSION=$version" \
    "${tags[@]}" --metadata-file "$work/image.json" . >&2
  echo "$image@$(jq -r '."containerimage.digest"' "$work/image.json")"
}

# channel_json <channel> <version> <image> <release tag> <name prefix> <notes, or empty> [releases]
channel_json() {
  local channel=$1 version=$2 ref=$3 tag=$4 prefix=$5 notes=$6 releases=${7:-null} arch name binaries='{}'
  for arch in "${!ASSET_ARCH[@]}"; do
    name="$prefix-linux-${ASSET_ARCH[$arch]}.gz"
    binaries=$(jq --arg key "linux-${ASSET_ARCH[$arch]}" --arg url "$(url_of "$tag" "$name")" \
      --arg sha256 "$(sha256sum "$work/$name" | cut -d' ' -f1)" --argjson size "$(stat -c %s "$work/$name")" \
      --arg unpacked "$(sha256sum "$dist/$arch/zirkular" | cut -d' ' -f1)" \
      '.[$key] = {url: $url, sha256: $sha256, size: $size, unpacked_sha256: $unpacked}' <<<"$binaries")
  done
  # Compact: a server refuses a channel file over 64 kB (src/releases.rs).
  jq -nc --arg channel "$channel" --arg version "$version" --argjson build "$NUMBER" --arg sha "${SHA:0:8}" \
    --arg commit "$SHA" --arg built_at "$BUILT_AT" --arg image "$ref" --arg notes "$notes" --argjson releases "$releases" --argjson binaries "$binaries" \
    '{channel: $channel, version: $version, build: $build, sha: $sha, commit: $commit, built_at: $built_at,
      image: $image} + (if $notes == "" then {} else {notes: $notes} end)
      + (if $releases == null then {} else {releases: $releases} end) + {binaries: $binaries}'
}

ensure_builds_release() {
  gh release view "$BUILDS_TAG" >/dev/null 2>&1 || gh release create "$BUILDS_TAG" --prerelease --latest=false \
    --target "$SHA" --title "Zirkular server builds" \
    --notes "The newest builds of main, and the channel files main.json and release.json. See docs/deploy.md."
}

builds_assets() {
  gh release view "$BUILDS_TAG" --json assets --jq '.assets[].name'
}

# The main builds that have a binary there, as "<number> <commit>", newest first.
main_builds() { # main_builds <assets>
  sed -nE "s/^zirkular-main-($NUMBER_SHAPE)-([0-9a-f]{40})-linux-.*\.gz$/\1 \3/p" <<<"$1" | sort -k1,1nr -u
}

# Points main.json and the image tag `main` at the newest build that is complete (its <commit>.json is
# there), which need not be this one: a run that finishes late never takes the channel back.
point_main() {
  local assets number commit
  assets=$(builds_assets)
  while read -r number commit; do
    grep -qx "$commit.json" <<<"$assets" || continue
    gh release download "$BUILDS_TAG" -p "$commit.json" -O "$work/main.json" --clobber
    docker buildx imagetools create --tag "$image:main" "$(jq -r .image "$work/main.json")"
    gh release upload "$BUILDS_TAG" "$work/main.json" --clobber
    return
  done < <(main_builds "$assets")
  fail "no complete build on $BUILDS_TAG"
}

# Keeps the newest KEPT_MAIN_BUILDS complete builds, anything newer than them, and this run's.
prune_main() {
  local assets number commit name kept=0
  assets=$(builds_assets)
  while read -r number commit; do
    if [ "$kept" -lt "$KEPT_MAIN_BUILDS" ]; then
      ! grep -qx "$commit.json" <<<"$assets" || kept=$((kept + 1))
      continue
    fi
    [ "$commit" != "$SHA" ] || continue
    # The .json goes first: a build without one is nobody's, so a half-done delete is finished later.
    for name in "$commit.json" $(grep -E "^zirkular-main-$number-$commit-" <<<"$assets"); do
      ! grep -qx "$name" <<<"$assets" || gh release delete-asset "$BUILDS_TAG" "$name" --yes
    done
  done < <(main_builds "$assets")
}

publish_main() {
  local version="main-${SHA:0:8}" prefix="zirkular-main-$NUMBER-$SHA" ref
  prepare "$prefix"
  ensure_builds_release
  # A commit is published once: its <commit>.json is written last, and nothing under it changes.
  if ! builds_assets | grep -x "$SHA.json" >/dev/null; then
    ref=$(build_image "$version" "$version")
    gh release upload "$BUILDS_TAG" "$work/$prefix"-linux-*.gz --clobber
    channel_json main "$version" "$ref" "$BUILDS_TAG" "$prefix" "" >"$work/$SHA.json"
    gh release upload "$BUILDS_TAG" "$work/$SHA.json" --clobber
  fi
  point_main
  prune_main
}

# newest_of <versions, one a line> [prefix]: the highest of those that begin with the prefix.
newest_of() {
  awk -v prefix="${2:-}" 'index($0, prefix) == 1' <<<"$1" | sort -V | tail -n 1
}

# released_with <version> <tag prefix>: every released version with such a tag, and this one.
released_with() {
  local released
  released=$(gh release list --exclude-drafts --limit 1000 --json tagName --jq '.[].tagName')
  printf '%s\n%s\n' "$(sed -nE "s/^$2($VERSION_SHAPE)$/\1/p" <<<"$released")" "$1"
}

require_version() {
  [[ $VERSION =~ ^$VERSION_SHAPE$ ]] || fail "VERSION must look like 1.2.3, got $VERSION"
}

publish_release() {
  local tag="server-v$VERSION" prefix="zirkular-$VERSION" minor=${VERSION%.*} released tags ref entry recent
  require_version
  # Before anything goes out: a release says what it brings.
  entry=$(tools/changelog.sh notes changelog.json "$VERSION")
  recent=$(tools/changelog.sh recent changelog.json "$VERSION")
  prepare "$prefix"
  released=$(released_with "$VERSION" server-v)
  # An older version tagged later must not move `1.2`, `latest` or release.json back.
  tags=("$VERSION")
  [ "$(newest_of "$released" "$minor.")" != "$VERSION" ] || tags+=("$minor")
  [ "$(newest_of "$released")" != "$VERSION" ] || tags+=(latest)
  ref=$(build_image "$VERSION" "${tags[@]}")

  (cd "$work" && sha256sum "$prefix"-linux-*.gz >SHA256SUMS)
  if gh release view "$tag" >/dev/null 2>&1; then
    gh release upload "$tag" "$work/$prefix"-linux-*.gz "$work/SHA256SUMS" --clobber
  else
    # Never "Latest": the Mac app's updater reads releases/latest.
    gh release create "$tag" "$work/$prefix"-linux-*.gz "$work/SHA256SUMS" --verify-tag --latest=false \
      --title "Zirkular server $VERSION" \
      --notes "$entry

Docker image \`$ref\`. The binaries are static Linux builds. See docs/deploy.md."
  fi

  [ "$(newest_of "$released")" = "$VERSION" ] || return 0
  ensure_builds_release
  channel_json release "$VERSION" "$ref" "$tag" "$prefix" \
    "https://github.com/$GITHUB_REPOSITORY/releases/tag/$tag" "$recent" >"$work/release.json"
  gh release upload "$BUILDS_TAG" "$work/release.json" --clobber
}

# The app reads android.json to learn of a newer version, and gets the APK from where it says.
publish_android() { # publish_android <apk>
  local tag="android-v$VERSION" name="zirkular-$VERSION.apk" released entry recent
  require_version
  [ -s "$1" ] || fail "no APK at $1"
  entry=$(tools/changelog.sh notes android/changelog.json "$VERSION")
  recent=$(tools/changelog.sh recent android/changelog.json "$VERSION")
  cp "$1" "$work/$name"
  if gh release view "$tag" >/dev/null 2>&1; then
    gh release upload "$tag" "$work/$name" --clobber
  else
    # Never "Latest": the Mac app's updater reads releases/latest.
    gh release create "$tag" "$work/$name" --verify-tag --latest=false --title "Zirkular for Android $VERSION" \
      --notes "$entry

Signed APK of Zirkular for Android $VERSION."
  fi

  # An older version tagged later must not move android.json back.
  released=$(released_with "$VERSION" android-v)
  [ "$(newest_of "$released")" = "$VERSION" ] || return 0
  ensure_builds_release
  # Compact: the app refuses a file over 64 kB (UpdateSource.kt).
  jq -nc --arg version "$VERSION" --arg url "$(url_of "$tag" "$name")" --argjson releases "$recent" \
    --arg sha256 "$(sha256sum "$work/$name" | cut -d' ' -f1)" --argjson size "$(stat -c %s "$work/$name")" \
    '{version: $version, url: $url, sha256: $sha256, size: $size, releases: $releases}' >"$work/android.json"
  gh release upload "$BUILDS_TAG" "$work/android.json" --clobber
}

in_workdir() { # in_workdir <command>...: with a temporary folder in $work
  : "${SHA:?}" "${GITHUB_REPOSITORY:?}"
  work=$(mktemp -d)
  trap 'rm -rf "${work:?}"' EXIT
  "$@"
}

publish() { # publish <main|release> <dist>
  : "${NUMBER:?}" "${BUILT_AT:?}"
  image="ghcr.io/${GITHUB_REPOSITORY,,}"
  dist=$2
  "publish_$1"
}

case "${1:-}" in
  check-tag) check_tag "$2" "$3" ;;
  main | release) in_workdir publish "$1" "$2" ;;
  android) in_workdir publish_android "$2" ;;
  *) fail "usage: publish.sh check-tag <tag> <commit> | main <dist> | release <dist> | android <apk>" ;;
esac
