#!/usr/bin/env bash
# Isolated test for deploy/relay-deploy.sh and deploy/relay-secrets.sh: fake HOME, a fake
# wrangler and a fake curl that record what they receive. Nothing reaches Cloudflare, and no
# secret value may appear in the scripts' output or in a command line.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT

export HOME="$tmp/home"
log="$tmp/log"
mkdir -p "$HOME/.config/zirkular" "$HOME/bin" "$log"

HOST=relay.fake-host.test
TOKEN=cf-token-TOKEN-VALUE-1234
ACCOUNT=cf-account-ACCOUNT-VALUE-5678
FCM_MARKER=fcm-private-key-MARKER-9999

cat >"$HOME/.config/zirkular/deploy.env" <<EOF2
# comments and other settings are fine
ZK_ROUTE_CMD=true
ZIRKULAR_PUSH_RELAY_HOST=$HOST
EOF2
cat >"$HOME/.config/zirkular/cloudflare-workers.env" <<EOF2
CLOUDFLARE_API_TOKEN=$TOKEN
CLOUDFLARE_ACCOUNT_ID=$ACCOUNT
EOF2
printf '{"type":"service_account","project_id":"p","private_key":"%s"}\n' "$FCM_MARKER" >"$HOME/.config/zirkular/fcm-service-account.json"

# Records every call: arguments, stdin (for `secret`), the config it was given, and its credentials.
cat >"$HOME/bin/wrangler" <<'EOF2'
#!/usr/bin/env bash
n=$(( $(find "$FAKE_LOG" -name 'wrangler-*.args' | wc -l) + 1 ))
printf '%s\n' "$@" >"$FAKE_LOG/wrangler-$n.args"
printf '%s' "${CLOUDFLARE_API_TOKEN:-}|${CLOUDFLARE_ACCOUNT_ID:-}" >"$FAKE_LOG/wrangler-$n.credentials"
pwd >"$FAKE_LOG/wrangler-$n.cwd"
while [ $# -gt 0 ]; do
  [ "$1" = --config ] && { cp "$2" "$FAKE_LOG/wrangler-$n.config"; echo "$2" >"$FAKE_LOG/wrangler-$n.configpath"; }
  shift
done
if [ "${FAKE_WRANGLER_READS_STDIN:-}" = 1 ]; then cat >"$FAKE_LOG/wrangler-$n.stdin"; fi
exit 0
EOF2
cat >"$HOME/bin/curl" <<'EOF2'
#!/usr/bin/env bash
printf '%s\n' "$@" >>"$FAKE_LOG/curl.args"
if [ "${FAKE_CURL_FAILS:-}" = 1 ]; then exit 22; fi
echo "Zirkular push relay: forwards encrypted Web Push messages to Android through FCM."
EOF2
chmod +x "$HOME/bin/wrangler" "$HOME/bin/curl"
export PATH="$HOME/bin:$PATH" FAKE_LOG="$log" WRANGLER_BIN="$HOME/bin/wrangler"
export RELAY_CHECK_TRIES=2 RELAY_CHECK_SLEEP=0

fail() { echo "FAIL: $*" >&2; exit 1; }
assert_eq() { [ "$1" = "$2" ] || fail "$3: expected [$2], got [$1]"; }
assert_contains() { grep -qF -- "$2" <<<"$1" || fail "$3: [$2] not in [$1]"; }
assert_no_secrets() { # text name
  local value
  for value in "$TOKEN" "$ACCOUNT" "$FCM_MARKER" "$(cat "$HOME/.config/zirkular/relay-seal.key" 2>/dev/null || true)"; do
    [ -z "$value" ] && continue
    grep -qF -- "$value" <<<"$1" && fail "$2 leaked a secret value"
  done
  return 0
}
reset_log() { find "$log" -type f -delete; }
run() { # name, command...: capture combined output and status
  local name=$1; shift
  set +e
  output="$("$@" 2>&1 </dev/null)"
  status=$?
  set -e
  assert_no_secrets "$output" "$name"
}

# --- relay-deploy.sh -------------------------------------------------------------------------
run deploy deploy/relay-deploy.sh
assert_eq "$status" 0 "deploy exit status ($output)"
args="$(cat "$log/wrangler-1.args")"
assert_contains "$args" deploy "deploy args"
assert_contains "$args" "RELAY_ORIGIN:https://$HOST" "deploy origin var"
assert_eq "$(cat "$log/wrangler-1.credentials")" "$TOKEN|$ACCOUNT" "deploy credentials reach wrangler"
assert_eq "$(cat "$log/wrangler-1.cwd")" "$root/relay" "deploy runs inside relay/"
config="$(cat "$log/wrangler-1.config")"
assert_contains "$config" "pattern = \"$HOST\"" "temporary config has the domain"
assert_contains "$config" "custom_domain = true" "temporary config uses a custom domain"
assert_contains "$config" 'name = "zirkular-push-relay"' "temporary config carries relay/wrangler.toml"
[ ! -e "$(cat "$log/wrangler-1.configpath")" ] || fail "the temporary config was not removed"
assert_contains "$(cat "$log/curl.args")" "https://$HOST/" "health check URL"
assert_contains "$output" "relay is up" "deploy output"
! grep -rqF "$HOST" relay/wrangler.toml || fail "the tracked wrangler config names the host"

reset_log
FAKE_CURL_FAILS=1 run deploy-down deploy/relay-deploy.sh
[ "$status" -ne 0 ] || fail "deploy should fail when the health check never passes"
assert_contains "$output" "did not answer like the relay" "failed health check message"

reset_log
sed -i '/ZIRKULAR_PUSH_RELAY_HOST/d' "$HOME/.config/zirkular/deploy.env"
run deploy-nohost deploy/relay-deploy.sh
[ "$status" -ne 0 ] || fail "deploy without a host should fail"
assert_contains "$output" ZIRKULAR_PUSH_RELAY_HOST "no host message"
[ ! -e "$log/wrangler-1.args" ] || fail "wrangler ran without a host"

echo 'ZIRKULAR_PUSH_RELAY_HOST=https://relay.fake-host.test/x' >>"$HOME/.config/zirkular/deploy.env"
run deploy-urlhost deploy/relay-deploy.sh
[ "$status" -ne 0 ] || fail "deploy should refuse a host with a scheme"
[ ! -e "$log/wrangler-1.args" ] || fail "wrangler ran with a malformed host"

# --- relay-secrets.sh ------------------------------------------------------------------------
reset_log
export FAKE_WRANGLER_READS_STDIN=1
seal_file="$HOME/.config/zirkular/relay-seal.key"
run secrets deploy/relay-secrets.sh
assert_eq "$status" 0 "secrets exit status ($output)"
assert_eq "$(stat -c %a "$seal_file")" 600 "seal key mode"
assert_eq "$(base64 -d <"$seal_file" | wc -c)" 32 "seal key is 32 bytes"
assert_eq "$(cat "$log/wrangler-1.args" | tr '\n' ' ')" "secret put SEAL_KEY " "first secret call"
assert_eq "$(cat "$log/wrangler-2.args" | tr '\n' ' ')" "secret put FCM_SERVICE_ACCOUNT " "second secret call"
assert_eq "$(cat "$log/wrangler-1.stdin")" "$(cat "$seal_file")" "SEAL_KEY on stdin"
cmp "$log/wrangler-2.stdin" "$HOME/.config/zirkular/fcm-service-account.json" || fail "FCM_SERVICE_ACCOUNT on stdin differs from the file"
assert_eq "$(cat "$log/wrangler-1.credentials")" "$TOKEN|$ACCOUNT" "secrets credentials reach wrangler"
! grep -qF -e "$FCM_MARKER" -e "$(cat "$seal_file")" "$log"/wrangler-*.args || fail "a secret value reached a command line"

key_before="$(cat "$seal_file")"
reset_log
run secrets-again deploy/relay-secrets.sh
assert_eq "$status" 0 "second secrets run ($output)"
assert_eq "$(cat "$seal_file")" "$key_before" "the seal key is kept between runs"
assert_eq "$(cat "$log/wrangler-1.stdin")" "$key_before" "the kept key is the one put"

reset_log
mv "$HOME/.config/zirkular/fcm-service-account.json" "$HOME/.config/zirkular/fcm.moved"
run secrets-nofcm deploy/relay-secrets.sh
[ "$status" -ne 0 ] || fail "secrets without the Firebase file should fail"
assert_contains "$output" fcm-service-account.json "missing Firebase file message"
[ ! -e "$log/wrangler-1.args" ] || fail "wrangler ran without the Firebase file"

echo "relay scripts: ok"
