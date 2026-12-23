#!/usr/bin/env bash
# Builds the public site (site/) and deploys site/dist/ to a Cloudflare Worker (static assets only) on
# the operator's custom domain.
#
# The hostname and the Cloudflare credentials are not in this repo. They come from:
#   ~/.config/zirkular/deploy.env              ZIRKULAR_SITE_HOST=<hostname, no scheme>
#   ~/.config/zirkular/cloudflare-workers.env  CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID
#
# The build gets the hostname, for the canonical and Open Graph addresses, and never the credentials.
# Then `wrangler deploy` with a temporary config, then GET https://<host>/ until it answers with the
# page of this build. Wrangler is the relay's (npm ci in relay/), or WRANGLER_BIN.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
deploy_env="${ZK_DEPLOY_ENV:-$HOME/.config/zirkular/deploy.env}"
cloudflare_env="${ZK_CLOUDFLARE_ENV:-$HOME/.config/zirkular/cloudflare-workers.env}"
wrangler="${WRANGLER_BIN:-$root/relay/node_modules/.bin/wrangler}"
build="${ZK_SITE_BUILD_CMD:-node $root/site/build.mjs}"
dist="${ZK_SITE_DIST:-$root/site/dist}"
check_tries="${SITE_CHECK_TRIES:-10}"
check_sleep="${SITE_CHECK_SLEEP:-6}"

fail() { echo "site-deploy: $*" >&2; exit 1; }

load() { # file: source an env file without printing anything from it
  [ -f "$1" ] || fail "missing $1"
  # shellcheck disable=SC1090
  . "$1"
}

load "$deploy_env"
load "$cloudflare_env"
export -n CLOUDFLARE_API_TOKEN CLOUDFLARE_ACCOUNT_ID

host="${ZIRKULAR_SITE_HOST:-}"
[ -n "$host" ] || fail "ZIRKULAR_SITE_HOST is not set in $deploy_env (a hostname such as www.example.com)"
[[ "$host" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || fail "ZIRKULAR_SITE_HOST must be a bare hostname, without a scheme or a path"
[ -n "${CLOUDFLARE_API_TOKEN:-}" ] || fail "CLOUDFLARE_API_TOKEN is not set in $cloudflare_env"
[ -n "${CLOUDFLARE_ACCOUNT_ID:-}" ] || fail "CLOUDFLARE_ACCOUNT_ID is not set in $cloudflare_env"
[ -x "$wrangler" ] || fail "wrangler not found at $wrangler: run npm ci in relay/ first"

ZIRKULAR_SITE_HOST="$host" $build || fail "the site build failed"
mark="$(grep -o '<meta name="zirkular-build" content="[0-9a-f]*">' "$dist/index.html")" || fail "$dist/index.html has no build mark"

tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT
cat >"$tmp/wrangler.toml" <<EOF
name = "zirkular-site"
compatibility_date = "2026-12-01"
workers_dev = false
preview_urls = false
routes = [{ pattern = "$host", custom_domain = true }]

[assets]
directory = "$dist"
EOF

CLOUDFLARE_API_TOKEN="$CLOUDFLARE_API_TOKEN" CLOUDFLARE_ACCOUNT_ID="$CLOUDFLARE_ACCOUNT_ID" \
  "$wrangler" deploy --config "$tmp/wrangler.toml"

echo "Checking https://$host/ ..."
for ((try = 1; try <= check_tries; try++)); do
  if answer="$(curl -fsS --max-time 10 "https://$host/" 2>/dev/null)" && [[ "$answer" == *"$mark"* ]]; then
    echo "the site is up: https://$host/ serves this build"
    exit 0
  fi
  [ "$try" -lt "$check_tries" ] && sleep "$check_sleep"
done
fail "https://$host/ did not answer with this build after $check_tries tries (a new custom domain can take a minute for DNS and the certificate; run again)"
