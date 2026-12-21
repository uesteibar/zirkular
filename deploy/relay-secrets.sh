#!/usr/bin/env bash
# Puts the relay's two secrets on Cloudflare, through stdin, never on a command line or in output:
#   SEAL_KEY             generated once into ~/.config/zirkular/relay-seal.key (mode 600), then reused.
#                        Losing or changing it invalidates every endpoint the relay ever handed out.
#   FCM_SERVICE_ACCOUNT  the Firebase service-account JSON in ~/.config/zirkular/fcm-service-account.json
# Credentials come from ~/.config/zirkular/cloudflare-workers.env. Run relay-deploy.sh first.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
relay="$root/relay"
config_dir="$HOME/.config/zirkular"
cloudflare_env="${ZK_CLOUDFLARE_ENV:-$config_dir/cloudflare-workers.env}"
seal_file="$config_dir/relay-seal.key"
service_account_file="$config_dir/fcm-service-account.json"
wrangler="${WRANGLER_BIN:-$relay/node_modules/.bin/wrangler}"

fail() { echo "relay-secrets: $*" >&2; exit 1; }

[ -f "$cloudflare_env" ] || fail "missing $cloudflare_env"
set -a
# shellcheck disable=SC1090
. "$cloudflare_env"
set +a
[ -n "${CLOUDFLARE_API_TOKEN:-}" ] || fail "CLOUDFLARE_API_TOKEN is not set in $cloudflare_env"
[ -n "${CLOUDFLARE_ACCOUNT_ID:-}" ] || fail "CLOUDFLARE_ACCOUNT_ID is not set in $cloudflare_env"
export CLOUDFLARE_API_TOKEN CLOUDFLARE_ACCOUNT_ID
[ -x "$wrangler" ] || fail "wrangler not found at $wrangler: run npm ci in relay/ first"
[ -s "$service_account_file" ] || fail "missing $service_account_file (Firebase console > Project settings > Service accounts > Generate new private key)"
grep -q '"private_key"' "$service_account_file" || fail "$service_account_file does not look like a service-account JSON"

if [ ! -s "$seal_file" ]; then
  mkdir -p "$config_dir"
  (umask 077 && head -c 32 /dev/urandom | base64 | tr -d '\n' >"$seal_file")
  echo "Generated a new seal key in $seal_file"
fi
chmod 600 "$seal_file"

put() { # name, file: the file's content goes to wrangler on stdin
  (cd "$relay" && "$wrangler" secret put "$1" <"$2" >/dev/null)
  echo "Set $1"
}

put SEAL_KEY "$seal_file"
put FCM_SERVICE_ACCOUNT "$service_account_file"
