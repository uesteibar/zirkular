#!/usr/bin/env bash
# Isolated test for tools/warm-worktree.sh: a temp repo with a built main checkout and a new worktree,
# a `cp` that acts like a filesystem that clones (or one that cannot) and a stub npm.
set -euo pipefail
cd "$(dirname "$0")/.."
script="$(pwd)/tools/warm-worktree.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT
export ZK_T="$tmp" PATH="$tmp/stubs:$PATH"
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
real_cp="$(command -v cp)"
main="$tmp/main"
new="$main/worktrees/x"

fail() {
  echo "FAIL: $*" >&2
  [ ! -f "$tmp/out" ] || cat "$tmp/out" >&2
  exit 1
}

mkdir -p "$tmp/stubs"
# Clones with a plain copy, so the test runs on any filesystem. With no-clone, it leaves half a copy
# and fails, as `cp --reflink=always` does where the filesystem cannot.
cat >"$tmp/stubs/cp" <<EOF
#!/usr/bin/env bash
[ "\$2" = --reflink=always ] || { echo "a real copy: cp \$*" >>"\$ZK_T/real-copies"; exit 1; }
if [ -e "\$ZK_T/no-clone" ]; then mkdir -p "\$4/half"; exit 1; fi
exec "$real_cp" -a "\$3" "\$4"
EOF
cat >"$tmp/stubs/npm" <<'EOF'
#!/usr/bin/env bash
echo "npm $*" >>"$ZK_T/npm"
EOF
chmod +x "$tmp/stubs/"*

git init --quiet --initial-branch=main "$main"
mkdir -p "$main/web"
echo lock-1 >"$main/web/package-lock.json"
git -C "$main" add -A
git -C "$main" -c user.name=t -c user.email=t@t commit --quiet -m base

# What a build leaves: a dependency's and the crate's (a library, and a test binary of an older build).
debug="$main/target/debug"
mkdir -p "$debug"/.fingerprint/{serde-aaaa,zirkular-bbbb,zirkular-cccc} "$debug"/build/{serde-aaaa,zirkular-bbbb} \
  "$debug/deps" "$debug/incremental" "$main/web/node_modules"
touch "$debug"/deps/{libserde-aaaa.rlib,serde-aaaa.d,libzirkular-bbbb.rlib,zirkular-bbbb.d,sync-cccc,sync-cccc.d}
touch -d '2020-01-01' "$main/web/package-lock.json"
echo installed >"$main/web/node_modules/.package-lock.json"

fresh() { # a new worktree, as `just worktree` makes one
  git -C "$main" worktree remove --force "$new" 2>/dev/null || true
  git -C "$main" worktree prune
  git -C "$main" worktree add --quiet --detach "$new"
  rm -f "$tmp/no-clone" "$tmp/npm" "$tmp/real-copies"
}
warm() {
  "$script" "$new" >"$tmp/out" 2>&1 || fail "warm-worktree.sh failed"
  [ ! -e "$tmp/real-copies" ] || fail "$(cat "$tmp/real-copies")"
}
files() { (cd "$1" && find . -type f -o -type d -empty | sort | tr '\n' ' '); }

before="$(files "$main/target")"

# The dependencies' builds and the web dependencies are cloned; the crate's own builds are not.
fresh
warm
for kept in .fingerprint/serde-aaaa build/serde-aaaa deps/libserde-aaaa.rlib deps/serde-aaaa.d; do
  [ -e "$new/target/debug/$kept" ] || fail "cloned: $kept"
done
[ -z "$(find "$new/target" -name '*zirkular*' -o -name 'sync-*')" ] || fail "the crate's builds are left out"
[ ! -e "$new/target/debug/incremental" ] || fail "no incremental cache"
[ -e "$new/web/node_modules/.package-lock.json" ] || fail "web dependencies cloned"
[ ! -e "$tmp/npm" ] || fail "and not installed again"
[ "$(files "$main/target")" = "$before" ] || fail "the main checkout is as it was"

# What the worktree already has stays as it is.
echo mine >"$new/target/debug/deps/mine"
warm
[ -e "$new/target/debug/deps/mine" ] || fail "an existing target is not touched"

# A filesystem that cannot clone: nothing half-copied stays, and the web dependencies are installed.
fresh
touch "$tmp/no-clone"
warm
[ ! -e "$new/target" ] || fail "no half-cloned target"
[ ! -e "$new/web/node_modules" ] || fail "no half-cloned node_modules"
grep -qx "npm ci" "$tmp/npm" || fail "npm ci instead"

# Another lock file, or a main checkout whose install is older than its lock: install.
fresh
echo lock-2 >"$new/web/package-lock.json"
warm
grep -qx "npm ci" "$tmp/npm" || fail "another lock: npm ci"
[ -e "$new/target/debug/deps/libserde-aaaa.rlib" ] || fail "the Rust dependencies are cloned still"
fresh
touch -d '2019-01-01' "$main/web/node_modules/.package-lock.json"
warm
grep -qx "npm ci" "$tmp/npm" || fail "stale install: npm ci"

echo "warm-worktree tests: ok"
