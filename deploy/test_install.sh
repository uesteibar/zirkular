#!/usr/bin/env bash
# Isolated test for install.sh, with shellcheck first. It runs under `sh` with a PATH of its own: the
# tools it may use, a fake curl and wget that serve a folder, and a fake uname. Nothing leaves the
# machine.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
command -v shellcheck >/dev/null || { echo "FAIL: shellcheck is not installed" >&2; exit 1; }
shellcheck "$root/install.sh"

tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT
export ZK_T="$tmp"
web="$tmp/web"

fail() {
  echo "FAIL: $*" >&2
  [ ! -f "$tmp/out" ] || cat "$tmp/out" >&2
  exit 1
}

mkdir -p "$tmp/tools" "$tmp/stubs" "$web"
for tool in sh bash tr sed grep cut mktemp mkdir rm mv cp chmod cat tail head gzip sha256sum; do
  ln -s "$(command -v "$tool")" "$tmp/tools/$tool"
done

# A URL under the releases is a file under web/. `<file>.404s` holds how many times it is missing
# before it is there.
cat >"$tmp/stubs/serve" <<'EOF'
#!/bin/sh
# serve <url> <out>
file="$ZK_T/web/${1#https://github.com/uesteibar/zirkular/releases/download/}"
echo "$1" >>"$ZK_T/asked"
if [ -f "$file.404s" ]; then
  left=$(cat "$file.404s")
  if [ "$left" -gt 0 ]; then
    echo $((left - 1)) >"$file.404s"
    exit 44
  fi
fi
[ -f "$file" ] || exit 44
cp "$file" "$2"
EOF
cat >"$tmp/stubs/curl" <<'EOF'
#!/bin/sh
while [ $# -gt 1 ]; do
  [ "$1" != -o ] || out=$2
  shift
done
"${0%/*}/serve" "$1" "$out" || { echo "curl: (22) The requested URL returned error: 404" >&2; exit 22; }
EOF
cat >"$tmp/stubs/wget" <<'EOF'
#!/bin/sh
[ "$1" = -O ] || { echo "unexpected: wget $*" >&2; exit 2; }
"${0%/*}/serve" "$3" "$2" || { echo "wget: server returned error: HTTP/1.1 404 Not Found" >&2; exit 1; }
EOF
cat >"$tmp/stubs/uname" <<'EOF'
#!/bin/sh
case $1 in
  -s) echo "${ZK_OS:-Linux}" ;;
  -m) echo "${ZK_ARCH:-x86_64}" ;;
esac
EOF
printf '#!/bin/sh\n' >"$tmp/stubs/sleep"
chmod +x "$tmp/stubs/"*

sum() { sha256sum "$1" | cut -d ' ' -f 1; }

# publish <channel> <version>: a channel file as CI writes it, with one build for each arch.
publish() {
  local channel=$1 version=$2 arch builds="$web/server-builds" binaries=""
  local base=https://github.com/uesteibar/zirkular/releases/download/$version
  mkdir -p "$builds" "$web/$version"
  for arch in x86_64 aarch64; do
    printf '#!/bin/sh\necho "zirkular %s"\n# %s\n' "$version" "$arch" >"$tmp/bin"
    gzip -nc "$tmp/bin" >"$web/$version/$arch.gz"
    binaries+="${binaries:+,}
    \"linux-$arch\": {
      \"url\": \"$base/$arch.gz\",
      \"sha256\": \"$(sum "$web/$version/$arch.gz")\",
      \"size\": $(stat -c %s "$web/$version/$arch.gz"),
      \"unpacked_sha256\": \"$(sum "$tmp/bin")\"
    }"
  done
  cat >"$builds/$channel.json" <<EOF
{
  "channel": "$channel",
  "version": "$version",
  "build": 7,
  "sha": "0000000a",
  "image": "ghcr.io/acme/zirkular@sha256:00",
  "binaries": {$binaries
  }
}
EOF
}

# install [args...]: runs install.sh as piped into sh, keeping its output in $tmp/out.
install() {
  : >"$tmp/asked"
  env -i ZK_T="$tmp" HOME="$tmp/home" ZK_OS="${ZK_OS:-}" ZK_ARCH="${ZK_ARCH:-}" \
    PATH="${with_path:-}$tmp/stubs:$tmp/tools" sh -s -- "$@" <"$root/install.sh" >"$tmp/out" 2>&1
}
says() { grep -qF -- "$1" "$tmp/out" || fail "no '$1' in the output"; }
# Nothing is left in a folder an install gave up on, not even its temporary files.
empty() { [ ! -d "$1" ] || [ -z "$(ls -A "$1")" ] || fail "$1 is not empty: $(ls -A "$1")"; }

publish release 0.3.0
publish main main-1234abcd
home_bin="$tmp/home/.local/bin"

install || fail "a plain install"
says "✓ Installed zirkular 0.3.0 in $home_bin"
says "$home_bin/zirkular init"
says "$home_bin/zirkular user create --email"
says "$home_bin/zirkular serve"
says "Add $home_bin to your PATH"
[ "$("$home_bin/zirkular")" = "zirkular 0.3.0" ] || fail "the installed binary"
[ "$(ls -A "$home_bin")" = zirkular ] || fail "something beside the binary: $(ls -A "$home_bin")"

before=$(sum "$home_bin/zirkular")
publish release 0.4.0
install || fail "with one already there"
says "already there, so nothing changed"
says "zirkular update"
[ "$(sum "$home_bin/zirkular")" = "$before" ] || fail "it replaced the binary"
[ ! -s "$tmp/asked" ] || fail "it downloaded with one already there"

with_path="$tmp/bin-dir:" ZK_ARCH=aarch64 install --channel main --dir "$tmp/bin-dir/" || fail "main, arm64"
says "✓ Installed zirkular main-1234abcd in $tmp/bin-dir"
says "  zirkular serve"
! grep -qF "to your PATH" "$tmp/out" || fail "a PATH line for a folder on PATH"
grep -q '^# aarch64$' "$tmp/bin-dir/zirkular" || fail "not the arm64 build"

# Missing for a moment.
echo 2 >"$web/server-builds/release.json.404s"
echo 1 >"$web/0.4.0/x86_64.gz.404s"
install --dir "$tmp/a-moment" || fail "404 and then fine"
says "✓ Installed zirkular 0.4.0"

mv "$web/server-builds/release.json" "$tmp/release.json"
! install --dir "$tmp/none" || fail "installed without a release"
says "there is no release yet"
says "| sh -s -- --channel main"
empty "$tmp/none"
mv "$tmp/release.json" "$web/server-builds/release.json"

cp "$web/0.4.0/x86_64.gz" "$tmp/good.gz"
# The same binary inside, but not the published file.
gzip -dc "$tmp/good.gz" | gzip -1nc >"$web/0.4.0/x86_64.gz"
! install --dir "$tmp/bad-sum" || fail "installed a file that is not the published one"
says "does not match its sha256"
empty "$tmp/bad-sum"
cp "$tmp/good.gz" "$web/0.4.0/x86_64.gz"
# The packed file is right and what comes out of it is not.
cp "$web/server-builds/release.json" "$tmp/release.json"
sed -i 's/"unpacked_sha256": "[0-9a-f]*"/"unpacked_sha256": "00"/' "$web/server-builds/release.json"
! install --dir "$tmp/bad-unpacked" || fail "installed a binary that is not the published one"
says "does not match its sha256"
empty "$tmp/bad-unpacked"
cp "$tmp/release.json" "$web/server-builds/release.json"

sed -i 's|https://github.com/|https://acme.test/|' "$web/server-builds/release.json"
! install --dir "$tmp/elsewhere" || fail "downloaded from another host"
says "no download for linux-x86_64 on github.com"
empty "$tmp/elsewhere"
cp "$tmp/release.json" "$web/server-builds/release.json"

mv "$tmp/stubs/curl" "$tmp/curl"
install --dir "$tmp/with-wget" || fail "with wget only"
says "✓ Installed zirkular 0.4.0"
mv "$tmp/stubs/wget" "$tmp/wget"
! install --dir "$tmp/neither" || fail "installed without curl or wget"
says "this needs curl or wget"
mv "$tmp/curl" "$tmp/wget" "$tmp/stubs/"

! ZK_OS=Darwin install --dir "$tmp/mac" || fail "installed on macOS"
says "there is no macOS build: run Zirkular with Docker or build it from source"
! ZK_ARCH=riscv64 install --dir "$tmp/riscv" || fail "installed on riscv64"
says "there is no riscv64 build"
! install --channel nightly --dir "$tmp/nightly" || fail "an unknown channel"
says "--channel is release or main, not nightly"
! install --frobnicate || fail "an unknown option"
says "unknown option --frobnicate"

# A download of the script that stops anywhere runs nothing.
size=$(stat -c %s "$root/install.sh")
for cut in $(seq 200 200 "$size") $(seq $((size - 14)) $((size - 2))); do
  [ "$cut" -lt $((size - 1)) ] || continue
  : >"$tmp/asked"
  head -c "$cut" "$root/install.sh" |
    env -i ZK_T="$tmp" HOME="$tmp/cut-home" PATH="$tmp/stubs:$tmp/tools" sh >"$tmp/out" 2>&1 || true
  [ ! -s "$tmp/asked" ] && [ ! -e "$tmp/cut-home" ] || fail "the first $cut bytes did something"
done

echo "ok install.sh"
