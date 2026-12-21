#!/usr/bin/env bash
# Deploys the push relay (relay/) to Cloudflare Workers on the operator's custom domain.
#
# The hostname and the Cloudflare credentials are not in this repo. They come from:
#   ~/.config/zirkular/deploy.env              ZIRKULAR_PUSH_RELAY_HOST=<hostname, no scheme>
#   ~/.config/zirkular/cloudflare-workers.env  CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID
#
# It writes a temporary wrangler config (relay/wrangler.toml plus the custom domain), runs
# `wrangler deploy` with RELAY_ORIGIN set to https://<host>, removes the config, then checks
# GET https://<host>/. Secrets are set once with deploy/relay-secrets.sh.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
relay="$root/relay"
deploy_env="${ZK_DEPLOY_ENV:-$HOME/.config/zirkular/deploy.env}"
cloudflare_env="${ZK_CLOUDFLARE_ENV:-$HOME/.config/zirkular/cloudflare-workers.env}"
wrangler="${WRANGLER_BIN:-$relay/node_modules/.bin/wrangler}"
check_tries="${RELAY_CHECK_TRIES:-10}"
check_sleep="${RELAY_CHECK_SLEEP:-6}"

fail() { echo "relay-deploy: $*" >&2; exit 1; }

load() { # file: source an env file without printing anything from it
  [ -f "$1" ] || fail "missing $1"
  set -a
  # shellcheck disable=SC1090
  . "$1"
  set +a
}

load "$deploy_env"
load "$cloudflare_env"

host="${ZIRKULAR_PUSH_RELAY_HOST:-}"
[ -n "$host" ] || fail "ZIRKULAR_PUSH_RELAY_HOST is not set in $deploy_env (a hostname such as relay.example.com)"
[[ "$host" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || fail "ZIRKULAR_PUSH_RELAY_HOST must be a bare hostname, without a scheme or a path"
[ -n "${CLOUDFLARE_API_TOKEN:-}" ] || fail "CLOUDFLARE_API_TOKEN is not set in $cloudflare_env"
[ -n "${CLOUDFLARE_ACCOUNT_ID:-}" ] || fail "CLOUDFLARE_ACCOUNT_ID is not set in $cloudflare_env"
export CLOUDFLARE_API_TOKEN CLOUDFLARE_ACCOUNT_ID
[ -x "$wrangler" ] || fail "wrangler not found at $wrangler: run npm ci in relay/ first"

tmp="$(mktemp -d)"
trap 'rm -rf "${tmp:?}"' EXIT
# Top-level keys must come before the tables in relay/wrangler.toml, so the route goes first.
{
  printf 'routes = [{ pattern = "%s", custom_domain = true }]\n' "$host"
  cat "$relay/wrangler.toml"
} >"$tmp/wrangler.toml"

# The entry is given on the command line because it resolves from the current folder,
# while `main` in a config resolves from the config's own folder.
(cd "$relay" && "$wrangler" deploy src/index.ts --config "$tmp/wrangler.toml" --var "RELAY_ORIGIN:https://$host")

echo "Checking https://$host/ ..."
for ((try = 1; try <= check_tries; try++)); do
  if answer="$(curl -fsS --max-time 10 "https://$host/" 2>/dev/null)" && [[ "$answer" == *"push relay"* ]]; then
    echo "relay is up: $answer"
    exit 0
  fi
  [ "$try" -lt "$check_tries" ] && sleep "$check_sleep"
done
fail "https://$host/ did not answer like the relay after $check_tries tries (a new custom domain can take a minute for DNS and the certificate; run again)"
