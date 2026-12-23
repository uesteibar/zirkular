#!/usr/bin/env bash
# Isolated test for deploy/site-deploy.sh: fake HOME, a fake site build, a fake wrangler and a fake
# curl that record what they receive. Nothing reaches Cloudflare, and no secret value may appear in
# the script's output, in a command line or in the environment of the build.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$(pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT

export HOME="$tmp/home"
log="$tmp/log"
dist="$tmp/dist"
mkdir -p "$HOME/.config/zirkular" "$HOME/bin" "$log"

HOST=site.fake-host.test
TOKEN=cf-token-TOKEN-VALUE-1234
ACCOUNT=cf-account-ACCOUNT-VALUE-5678

write_settings() {
  cat >"$HOME/.config/zirkular/deploy.env" <<EOF2
# comments and other settings are fine
ZK_ROUTE_CMD=true
ZIRKULAR_SITE_HOST=$HOST
EOF2
  cat >"$HOME/.config/zirkular/cloudflare-workers.env" <<EOF2
CLOUDFLARE_API_TOKEN=$TOKEN
export CLOUDFLARE_ACCOUNT_ID=$ACCOUNT
EOF2
}
write_settings

# Writes a page with the build mark that FAKE_MARK names, and records the environment it saw.
cat >"$HOME/bin/site-build" <<'EOF2'
#!/usr/bin/env bash
env >"$FAKE_LOG/build.env"
[ "${FAKE_BUILD_FAILS:-}" = 1 ] && exit 1
mkdir -p "$ZK_SITE_DIST"
printf '<html><head><meta name="zirkular-build" content="%s">\n</head></html>\n' "${FAKE_MARK:-0a1b2c3d}" >"$ZK_SITE_DIST/index.html"
EOF2
cat >"$HOME/bin/wrangler" <<'EOF2'
#!/usr/bin/env bash
printf '%s\n' "$@" >"$FAKE_LOG/wrangler.args"
printf '%s' "${CLOUDFLARE_API_TOKEN:-}|${CLOUDFLARE_ACCOUNT_ID:-}" >"$FAKE_LOG/wrangler.credentials"
while [ $# -gt 0 ]; do
  [ "$1" = --config ] && { cp "$2" "$FAKE_LOG/wrangler.config"; echo "$2" >"$FAKE_LOG/wrangler.configpath"; }
  shift
done
[ "${FAKE_WRANGLER_FAILS:-}" = 1 ] && exit 1
exit 0
EOF2
# Answers with the built page, or with FAKE_SERVED_MARK's page: an older deploy still being served.
cat >"$HOME/bin/curl" <<'EOF2'
#!/usr/bin/env bash
printf '%s\n' "$@" >>"$FAKE_LOG/curl.args"
if [ "${FAKE_CURL_FAILS:-}" = 1 ]; then exit 22; fi
if [ -n "${FAKE_SERVED_MARK:-}" ]; then
  printf '<html><head><meta name="zirkular-build" content="%s">\n</head></html>\n' "$FAKE_SERVED_MARK"
else
  cat "$ZK_SITE_DIST/index.html"
fi
EOF2
chmod +x "$HOME/bin/site-build" "$HOME/bin/wrangler" "$HOME/bin/curl"
export PATH="$HOME/bin:$PATH" FAKE_LOG="$log" WRANGLER_BIN="$HOME/bin/wrangler"
export ZK_SITE_BUILD_CMD="$HOME/bin/site-build" ZK_SITE_DIST="$dist"
export SITE_CHECK_TRIES=2 SITE_CHECK_SLEEP=0
unset CLOUDFLARE_API_TOKEN CLOUDFLARE_ACCOUNT_ID ZIRKULAR_SITE_HOST

fail() { echo "FAIL: $*" >&2; exit 1; }
assert_eq() { [ "$1" = "$2" ] || fail "$3: expected [$2], got [$1]"; }
assert_contains() { grep -qF -- "$2" <<<"$1" || fail "$3: [$2] not in [$1]"; }
assert_no_secrets() { # text name
  local value
  for value in "$TOKEN" "$ACCOUNT"; do
    if grep -qF -- "$value" <<<"$1"; then fail "$2 leaked a secret value"; fi
  done
}
reset() { find "$log" -type f -delete; rm -rf "${dist:?}"; write_settings; }
run() { # name: run the deploy, keep combined output and status
  set +e
  output="$(deploy/site-deploy.sh 2>&1 </dev/null)"
  status=$?
  set -e
  assert_no_secrets "$output" "$1"
}
assert_not_deployed() { [ ! -e "$log/wrangler.args" ] || fail "$1: wrangler ran"; }

run deploy
assert_eq "$status" 0 "deploy exit status ($output)"
assert_contains "$(cat "$log/build.env")" "ZIRKULAR_SITE_HOST=$HOST" "the build gets the host"
assert_no_secrets "$(cat "$log/build.env")" "the build's environment"
assert_eq "$(sed -n 1p "$log/wrangler.args")" deploy "wrangler command"
assert_no_secrets "$(cat "$log/wrangler.args")" "wrangler's command line"
assert_eq "$(cat "$log/wrangler.credentials")" "$TOKEN|$ACCOUNT" "credentials reach wrangler"
config="$(cat "$log/wrangler.config")"
assert_contains "$config" 'name = "zirkular-site"' "Worker name"
assert_contains "$config" "pattern = \"$HOST\"" "custom domain"
assert_contains "$config" "custom_domain = true" "custom domain"
assert_contains "$config" "directory = \"$dist\"" "the assets are the built site"
assert_no_secrets "$config" "the wrangler config"
[ ! -e "$(cat "$log/wrangler.configpath")" ] || fail "the temporary config was not removed"
assert_contains "$(cat "$log/curl.args")" "https://$HOST/" "check URL"
assert_contains "$output" "the site is up" "deploy output"
! git -C "$root" grep -qF "$HOST" -- site deploy/site-deploy.sh || fail "a tracked file names the host"

reset
FAKE_SERVED_MARK=ffffffff run old-page
[ "$status" -ne 0 ] || fail "the check should not accept the page of an older build"
assert_contains "$output" "did not answer with this build" "old page message"

reset
FAKE_CURL_FAILS=1 run down
[ "$status" -ne 0 ] || fail "deploy should fail when the site never answers"
assert_contains "$output" "did not answer with this build" "no answer message"

reset
FAKE_BUILD_FAILS=1 run broken-build
[ "$status" -ne 0 ] || fail "deploy should fail when the build fails"
assert_not_deployed broken-build

reset
FAKE_WRANGLER_FAILS=1 run refused
[ "$status" -ne 0 ] || fail "deploy should fail when wrangler fails"
[ ! -e "$log/curl.args" ] || fail "checked the site after a failed deploy"

reset
sed -i '/ZIRKULAR_SITE_HOST/d' "$HOME/.config/zirkular/deploy.env"
run no-host
[ "$status" -ne 0 ] || fail "deploy without a host should fail"
assert_contains "$output" ZIRKULAR_SITE_HOST "no host message"
assert_not_deployed no-host

reset
echo 'ZIRKULAR_SITE_HOST=https://site.fake-host.test/x' >>"$HOME/.config/zirkular/deploy.env"
run url-host
[ "$status" -ne 0 ] || fail "deploy should refuse a host with a scheme"
assert_not_deployed url-host

reset
sed -i '/CLOUDFLARE_API_TOKEN/d' "$HOME/.config/zirkular/cloudflare-workers.env"
run no-token
[ "$status" -ne 0 ] || fail "deploy without a token should fail"
assert_contains "$output" CLOUDFLARE_API_TOKEN "no token message"
assert_not_deployed no-token

reset
rm "$HOME/.config/zirkular/cloudflare-workers.env"
run no-credentials
[ "$status" -ne 0 ] || fail "deploy without the credentials file should fail"
assert_contains "$output" cloudflare-workers.env "missing file message"
assert_not_deployed no-credentials

reset
WRANGLER_BIN="$tmp/nowhere" run no-wrangler
[ "$status" -ne 0 ] || fail "deploy without wrangler should fail"
assert_contains "$output" "npm ci" "missing wrangler message"

echo "site scripts: ok"
