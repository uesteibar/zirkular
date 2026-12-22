#!/usr/bin/env bash
# Isolated test for deploy/rollback.sh: fake HOME, systemctl and curl, and stub binaries that make
# a database of the schema they know. Never touches this host or the real data.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export HOME="$tmp/home" ZK_TEST_TMP="$tmp" ZK_HEALTH_WAIT=2
unset ZK_TEST_HOME ZK_DEPLOY_ENV ZK_SHIP_LOCK # it runs inside a ship, which holds the real lock
mkdir -p "$HOME/bin"
export PATH="$HOME/bin:$PATH"
home="$HOME/.local/share/zirkular-test"

fail() { echo "FAIL: $*" >&2; exit 1; }
assert_eq() { [ "$1" = "$2" ] || fail "$3: expected [$2], got [$1]"; }
assert_has() { grep -qF -- "$2" <<<"$1" || fail "$3: [$2] not in: $1"; }

cat >"$HOME/bin/systemctl" <<'EOF2'
#!/usr/bin/env bash
echo "$*" >>"$ZK_TEST_TMP/systemctl.log"
EOF2
cat >"$HOME/bin/curl" <<'EOF2'
#!/usr/bin/env bash
echo "{\"ok\":true,\"sha\":\"$("$HOME/.local/share/zirkular-test/bin/zirkular" version)\"}"
EOF2
chmod +x "$HOME/bin/systemctl" "$HOME/bin/curl"

stub() { # stub <path> <sha> <schema>
  cat >"$1" <<EOF2
#!/usr/bin/env bash
case "\$1" in
  version) echo $2 ;;
  init) sqlite3 "\$ZIRKULAR_HOME/zirkular.db" "CREATE TABLE schema_migrations (version INTEGER); INSERT INTO schema_migrations VALUES ($3);" ;;
esac
EOF2
  chmod +x "$1"
}

setup() { # setup <schema of the previous binary> <sql of the live database>
  rm -rf "$home"
  mkdir -p "$home/bin"
  : >"$tmp/systemctl.log"
  stub "$home/bin/zirkular" new1 33
  stub "$home/bin/zirkular.prev" old1 "$1"
  sqlite3 "$home/zirkular.db" "$2"
}

roll() { code=0; out=$(deploy/rollback.sh test 2>&1) || code=$?; }

table="CREATE TABLE workspaces (id TEXT, slug TEXT, deleted_at INTEGER);"
one="$table INSERT INTO workspaces VALUES ('w_1', 'zirkular', NULL);"
two="$one INSERT INTO workspaces VALUES ('w_2', 'home', NULL);"
deleted="$one INSERT INTO workspaces VALUES ('w_2', 'home', 1);"

# 1. A binary from before workspaces would show everything to everyone: refused, nothing changed.
for data in "$two" "$deleted"; do
  setup 28 "$data"
  roll
  assert_eq "$code" 1 "a rollback past workspaces is refused"
  assert_has "$out" "fix forward" "the refusal says what to do"
  assert_eq "$("$home/bin/zirkular" version)" new1 "the binary stays"
  assert_eq "$("$home/bin/zirkular.prev" version)" old1 "so does the previous one"
  assert_eq "$(cat "$tmp/systemctl.log")" "" "the service is not restarted"
done

# 2. Any other rollback swaps the binaries: one workspace, none yet, or a binary that knows them.
for case in "28|$one" "28|CREATE TABLE members (id TEXT);" "29|$two"; do
  setup "${case%%|*}" "${case#*|}"
  roll
  assert_eq "$code" 0 "schema ${case%%|*} rolls back ($out)"
  assert_eq "$("$home/bin/zirkular" version)" old1 "the previous binary is back"
  assert_has "$out" "rolled back test: sha old1" "it reports the sha"
done

# 3. A previous binary that cannot say what it knows is not trusted with two workspaces.
setup 28 "$two"
printf '#!/usr/bin/env bash\nexit 1\n' >"$home/bin/zirkular.prev"
roll
assert_eq "$code" 1 "an unknown schema is refused with two workspaces"
assert_eq "$("$home/bin/zirkular" version)" new1 "the binary stays"
echo "rollback tests: ok"
