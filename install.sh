#!/bin/sh
# Installs the Zirkular server's binary, and nothing else: no root, no service, no database.
#
#   curl -fsSL https://raw.githubusercontent.com/uesteibar/zirkular/main/install.sh | sh
#
# Options go after `sh -s --`: --channel main (every build of main, not only releases) and
# --dir <folder> (default ~/.local/bin). To update it later: `zirkular update`.
#
# All of it is in functions, called on the last line: a download that stops half way runs nothing.
set -eu

BUILDS=https://github.com/uesteibar/zirkular/releases/download/server-builds
SCRIPT=https://raw.githubusercontent.com/uesteibar/zirkular/main/install.sh
README=https://github.com/uesteibar/zirkular#install

fail() {
  printf 'error: %s\n' "$1" >&2
  exit 1
}

usage() {
  printf 'usage: install.sh [--channel release|main] [--dir <folder>]\n'
}

has() {
  command -v "$1" >/dev/null 2>&1
}

# Downloads $1 into $2, trying again: a channel file is absent for a moment while it is replaced.
# Returns 4 when it stayed a 404.
download() {
  tries=1
  while :; do
    if has curl; then
      curl -fsSL --proto '=https' --connect-timeout 20 --speed-limit 1000 --speed-time 60 \
        -o "$2" "$1" 2>"$tmp/why" && return 0
    else
      wget -O "$2" "$1" 2>"$tmp/why" && return 0
    fi
    [ "$tries" -lt 4 ] || break
    sleep "$tries"
    tries=$((tries + 1))
  done
  ! grep -qE 'error: 404|ERROR 404|404 Not Found' "$tmp/why" || return 4
  tail -n 3 "$tmp/why" >&2
  return 1
}

# The text value of the key $2 in the JSON $1, which has no spaces left.
value() {
  printf '%s' "$1" | sed -n "s/.*\"$2\":\"\([^\"]*\)\".*/\1/p"
}

check_sum() {
  got=$(sha256sum <"$1" | cut -d ' ' -f 1)
  [ "$got" = "$2" ] || fail "the download does not match its sha256: nothing installed"
}

main() {
  channel=release
  dir=
  while [ $# -gt 0 ]; do
    case $1 in
      --channel)
        [ $# -ge 2 ] || fail "--channel needs release or main"
        channel=$2
        shift 2
        ;;
      --dir)
        [ $# -ge 2 ] || fail "--dir needs a folder"
        dir=$2
        shift 2
        ;;
      -h | --help)
        usage
        return 0
        ;;
      *)
        usage >&2
        fail "unknown option $1"
        ;;
    esac
  done
  case $channel in
    release | main) ;;
    *) fail "--channel is release or main, not $channel" ;;
  esac
  if [ -z "$dir" ]; then
    [ -n "${HOME:-}" ] || fail "HOME is not set: name a folder with --dir"
    dir=$HOME/.local/bin
  fi
  [ "$dir" = / ] || dir=${dir%/}

  other="run Zirkular with Docker or build it from source: $README"
  os=$(uname -s)
  case $os in
    Linux) ;;
    Darwin) fail "there is no macOS build: $other" ;;
    *) fail "there is no $os build: $other" ;;
  esac
  machine=$(uname -m)
  case $machine in
    x86_64 | amd64) arch=x86_64 ;;
    aarch64 | arm64) arch=aarch64 ;;
    *) fail "there is no $machine build: $other" ;;
  esac

  target=$dir/zirkular
  if [ -e "$target" ] || [ -L "$target" ]; then
    printf '%s is already there, so nothing changed. To update it:\n→ %s update\n' "$target" "$target"
    return 0
  fi

  has curl || has wget || fail "this needs curl or wget"
  has gzip || fail "this needs gzip"
  has sha256sum || fail "this needs sha256sum"

  mkdir -p "$dir" || fail "cannot make $dir: name another folder with --dir"
  tmp=$(mktemp -d "$dir/.zirkular-install.XXXXXX") ||
    fail "cannot write in $dir: name another folder with --dir"
  trap 'rm -rf "${tmp:?}"' EXIT
  trap 'exit 1' HUP INT TERM

  status=0
  download "$BUILDS/$channel.json" "$tmp/channel.json" || status=$?
  if [ "$status" = 4 ] && [ "$channel" = release ]; then
    fail "there is no release yet. For the newest build of main:
  curl -fsSL $SCRIPT | sh -s -- --channel main"
  fi
  [ "$status" = 0 ] || fail "could not download $BUILDS/$channel.json"

  file=$(tr -d ' \n\r\t' <"$tmp/channel.json")
  asset=$(printf '%s' "$file" | sed -n "s/.*\"linux-$arch\":{\([^{}]*\)}.*/\1/p")
  version=$(value "$file" version)
  url=$(value "$asset" url)
  case $url in
    https://github.com/*) ;;
    *) fail "the $channel channel has no download for linux-$arch on github.com" ;;
  esac

  download "$url" "$tmp/zirkular.gz" || fail "could not download $url"
  check_sum "$tmp/zirkular.gz" "$(value "$asset" sha256)"
  gzip -dc "$tmp/zirkular.gz" >"$tmp/zirkular" || fail "could not unpack the download"
  check_sum "$tmp/zirkular" "$(value "$asset" unpacked_sha256)"
  chmod 755 "$tmp/zirkular"
  says=$("$tmp/zirkular" --version) || fail "the downloaded binary does not run here"
  [ "$says" = "zirkular $version" ] || fail "the download says '$says', not zirkular $version"
  mv "$tmp/zirkular" "$target"

  printf '✓ Installed zirkular %s in %s\n' "$version" "$dir"
  run=zirkular
  case :${PATH:-}: in
    *":$dir:"*) ;;
    *) run=$target ;;
  esac
  printf '\nNext:\n'
  printf '  %s init\n' "$run"
  printf '  %s user create --email you@acme.test --name "Your Name"\n' "$run"
  printf '  %s serve\n' "$run"
  [ "$run" = zirkular ] || printf '\nAdd %s to your PATH to call it as zirkular.\n' "$dir"
}

{ main "$@"; }
