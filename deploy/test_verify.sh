#!/usr/bin/env bash
# Isolated test for deploy/verify.sh and the CI matrix that runs it in parts: a copy of the script and
# of ci.yml in a temp folder, with stubs that log what each tool would have run.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT
export ZK_T="$tmp" PATH="$tmp/stubs:$PATH"
repo="$tmp/repo"

fail() {
  echo "FAIL: $*" >&2
  [ ! -f "$tmp/out" ] || cat "$tmp/out" >&2
  exit 1
}

stub() { # stub <path>, body on stdin
  cat >"$1"
  chmod +x "$1"
}

mkdir -p "$tmp/stubs" "$repo/deploy" "$repo/tools" "$repo/web" "$repo/tests" "$repo/.github/workflows"
cp "$root/deploy/verify.sh" "$repo/deploy/"
# The tests of the copy's cargo: two files and the laws.
touch "$repo/tests/api.rs" "$repo/tests/sync.rs" "$repo/tests/laws.rs"
printf 'law_%s: test\n' a b c d e >"$tmp/laws"

# Each logs one line per thing it runs: cargo one per test target and per law.
stub "$tmp/stubs/cargo" <<'EOF'
#!/usr/bin/env bash
[ ! -e "$ZK_T/fail-clippy" ] || [ "$1" != clippy ] || { echo "clippy says no"; exit 1; }
case "$*" in
  "test --test laws -- --list --format terse") cat "$ZK_T/laws" ;;
  "test --test laws -- --exact "*) shift 5; printf 'law %s\n' "$@" >>"$ZK_T/ran" ;;
  "test --lib "*) shift; printf 'target %s\n' "$*" | sed 's/ --test /\ntarget /g' >>"$ZK_T/ran" ;;
  *) echo "cargo $*" >>"$ZK_T/ran" ;;
esac
EOF
for tool in npm node python3; do
  stub "$tmp/stubs/$tool" <<EOF
#!/usr/bin/env bash
echo "$tool \$*" >>"\$ZK_T/ran"
EOF
done
for script in "$root"/deploy/test_*.sh "$root"/tools/test_*.sh; do
  stub "$repo/${script#"$root"/}" <<EOF
#!/usr/bin/env bash
echo "script ${script##*/}" >>"\$ZK_T/ran"
EOF
done

verify() { # verify [part...]: output in $tmp/out, what ran in $tmp/ran, sets $status
  : >"$tmp/ran"
  status=0
  (cd "$repo" && deploy/verify.sh "$@") >"$tmp/out" 2>&1 || status=$?
}
matrix() { sed -n 's/^ *- parts: *//p' "$repo/.github/workflows/ci.yml" | tr -d '"'; }
ci_yml() { cp "$root/.github/workflows/ci.yml" "$repo/.github/workflows/ci.yml"; }

# ---- CI's jobs together run what one machine runs -------------------------------------------
ci_yml
verify
[ "$status" = 0 ] || fail "verify of every part"
sort -u "$tmp/ran" >"$tmp/all"
for name in a b c d e; do
  [ "$(grep -cx "law law_$name" "$tmp/ran")" = 1 ] || fail "law_$name runs once"
done
grep -qx "target sync" "$tmp/all" || fail "a test file is picked up by itself"
! grep -qx "target laws" "$tmp/all" || fail "the laws run in their shards only"

: >"$tmp/jobs"
while read -r parts; do
  # shellcheck disable=SC2086
  verify $parts
  [ "$status" = 0 ] || fail "verify $parts"
  cat "$tmp/ran" >>"$tmp/jobs"
done < <(matrix)
missing=$(comm -23 "$tmp/all" <(sort -u "$tmp/jobs"))
[ -z "$missing" ] || fail "no CI job runs: $missing"
[ "$(grep -c '^law ' "$tmp/jobs")" = 5 ] || fail "CI runs each law once"

# ---- a part that CI forgets is not a pass ---------------------------------------------------
while read -r parts; do
  ci_yml
  sed -i "/- parts: $parts\$/d" "$repo/.github/workflows/ci.yml"
  [ "$(matrix | wc -l)" -lt "$(sed -n 's/^ *- parts: *//p' "$root/.github/workflows/ci.yml" | wc -l)" ] \
    || fail "the test did not drop the job of $parts"
  verify "$(matrix | head -n1 | cut -d' ' -f1)"
  [ "$status" != 0 ] || fail "ci.yml without the job of '$parts' passes"
  grep -q "ci.yml" "$tmp/out" || fail "and says where to look"
done < <(sed -n 's/^ *- parts: *//p' "$root/.github/workflows/ci.yml" | tr -d '"')

# ---- failures -------------------------------------------------------------------------------
ci_yml
touch "$tmp/fail-clippy"
verify lint
[ "$status" != 0 ] || fail "a failing part fails verify"
grep -q "FAILED lint" "$tmp/out" || fail "naming it"
grep -q "clippy says no" "$tmp/out" || fail "with its log"
rm "$tmp/fail-clippy"
verify lnit
[ "$status" != 0 ] || fail "an unknown part is refused"

echo "verify tests: ok"
