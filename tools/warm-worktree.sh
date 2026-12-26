#!/usr/bin/env bash
# Starts a new worktree warm (`just worktree`): clones the main checkout's dependency builds and web
# dependencies into it where the filesystem clones for free (btrfs, XFS). Never a real copy: without
# that, or with another lock file, the worktree starts as any fresh checkout.
set -euo pipefail
dir=$(cd "$1" && pwd)
main=$(git -C "$dir" worktree list --porcelain | sed -n '1s/^worktree //p')
CRATE=zirkular

clone() { # clone <folder>: from the main checkout, whole or not at all
  cp -a --reflink=always "$main/$1" "$dir/$1" 2>/dev/null && return
  rm -rf "${dir:?}/$1"
  return 1
}

# What cargo needs of the dependencies. .fingerprint first: cargo writes one after what it describes,
# so a build running in the main checkout meanwhile leaves none here without its files.
if [ -d "$main/target/debug/deps" ] && [ ! -e "$dir/target" ]; then
  mkdir -p "$dir/target/debug"
  if clone target/debug/.fingerprint && clone target/debug/build && clone target/debug/deps; then
    # The crate is built again anyway, and its old test binaries are most of the size.
    hashes=$(find "$dir/target/debug/.fingerprint" -maxdepth 1 -name "$CRATE-*" | sed 's/.*-/-/')
    if [ -n "$hashes" ]; then
      find "$dir/target/debug/deps" -maxdepth 1 | { grep -F -- "$hashes" || true; } | xargs -r -d '\n' rm -rf
      rm -rf "$dir"/target/debug/{.fingerprint,build}/"$CRATE"-*
    fi
  else
    rm -rf "${dir:?}/target"
    echo "cannot clone the main checkout's target: the first build compiles everything"
  fi
fi

# The install is the main checkout's: it must be of this lock file, and not older than it.
if [ ! -e "$dir/web/node_modules" ]; then
  if ! { cmp -s "$main/web/package-lock.json" "$dir/web/package-lock.json" &&
    [ "$main/web/node_modules/.package-lock.json" -nt "$main/web/package-lock.json" ] &&
    clone web/node_modules; }; then
    (cd "$dir/web" && npm ci)
  fi
fi
