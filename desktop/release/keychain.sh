#!/usr/bin/env bash
# Puts the Developer ID certificate of APPLE_CERTIFICATE (a base64 .p12) in a keychain of this
# runner and leaves its identity in APPLE_SIGNING_IDENTITY for the next steps. macOS only.
set -euo pipefail

keychain="$RUNNER_TEMP/release.keychain-db"
certificate="$RUNNER_TEMP/certificate.p12"
password="$(openssl rand -hex 24)"

printf '%s' "$APPLE_CERTIFICATE" | base64 --decode >"$certificate"
security create-keychain -p "$password" "$keychain"
# No auto-lock while the job waits for notarization.
security set-keychain-settings "$keychain"
security unlock-keychain -p "$password" "$keychain"
security import "$certificate" -k "$keychain" -f pkcs12 -P "$APPLE_CERTIFICATE_PASSWORD" -T /usr/bin/codesign
rm "$certificate"
# Without this codesign asks for the password in a dialog, and a runner has nobody to answer it.
security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "$password" "$keychain" >/dev/null
# codesign looks for the identity on the search list. The word splitting keeps the keychains there.
# shellcheck disable=SC2046
security list-keychains -d user -s "$keychain" $(security list-keychains -d user | tr -d '"')

# The hash, not the name: the name carries a person and a team, and these logs are public.
identity="$(security find-identity -v -p codesigning "$keychain" | awk '/"Developer ID Application:/ { print $2; exit }')"
if [ -z "$identity" ]; then
    echo "::error::APPLE_CERTIFICATE holds no valid Developer ID Application identity" >&2
    exit 1
fi
echo "APPLE_SIGNING_IDENTITY=$identity" >>"$GITHUB_ENV"
