set shell := ["bash", "-euo", "pipefail", "-c"]

default:
    @just --list

# Server on a free port, plus Vite with a proxy to it. Dev home: ./.zirkular
dev:
    #!/usr/bin/env bash
    set -euo pipefail
    cargo build
    bin="$PWD/target/debug/zirkular"
    home="${ZIRKULAR_HOME:-$PWD/.zirkular}"
    if [ ! -f "$home/zirkular.db" ]; then
        "$bin" --home "$home" init
        echo "devdevdev" | "$bin" --home "$home" user create \
            --email dev@zirkular.local --name Dev --role Admin
        echo "Dev login: dev@zirkular.local / devdevdev"
    fi
    port=$(node -e 'const s=require("net").createServer();s.listen(0,"127.0.0.1",()=>{console.log(s.address().port);s.close()})')
    "$bin" --home "$home" serve --port "$port" &
    server=$!
    trap 'kill "$server" 2>/dev/null || true' EXIT
    cd web
    ZIRKULAR_API="http://127.0.0.1:$port" npm run dev

# Everything CI checks, except the Android app (android-build, android-test; they need the Android SDK).
verify:
    deploy/verify.sh

# A git worktree under worktrees/<name> on a new branch, with web dependencies.
worktree name:
    git worktree add -b {{name}} worktrees/{{name}}
    cd worktrees/{{name}}/web && npm ci

# Release binary with the web app embedded.
build:
    cd web && npm run build
    cargo build --release

# Check the Bend proofs of the core laws (needs Bend 2 at ~/.bend/bin; see bend/REPORT.md)
bend:
    cd bend && BEND_NO_TELEMETRY=1 ~/.bend/bin/bend PROOF.bend && BEND_NO_TELEMETRY=1 ~/.bend/bin/bend model.bend

# The only path to prod: needs a clean main equal to origin/main, runs verify, rehearses on pre,
# deploys prod with backup, health check and automatic rollback.
ship:
    deploy/ship.sh

# Swap back to the previous binary (zirkular.prev), restart and check health.
rollback env="prod":
    deploy/rollback.sh {{env}}

# Deploy the current checkout to pre (dev, volatile data)
deploy-pre: build
    deploy/deploy.sh pre

# Replace the pre database with a copy of prod (drops sessions, tokens, codes)
pre-reset:
    deploy/pre-reset.sh

# Run a PR or branch (default: this checkout as it is) as its own instance with a copy of prod data; --fresh recopies it
[positional-arguments]
preview *args:
    deploy/preview.sh up "$@"

# Every preview instance: branch, sha, port, URL, running, PR state, size.
previews:
    deploy/preview.sh list

# Stop and remove previews: unit, route, data, binary, build checkout. Keys are pr-<n> or br-<name>.
[positional-arguments]
preview-rm +keys:
    deploy/preview.sh rm "$@"

# Remove the previews whose PR is merged or closed. `--dry-run` only lists them.
[positional-arguments]
previews-prune *args:
    deploy/preview.sh prune "$@"

# Android debug APK. Needs JDK 21 and the Android SDK (ANDROID_HOME); not part of verify.
android-build:
    cd android && ./gradlew assembleDebug

# Android unit tests and lint, as the Android workflow runs them.
android-test:
    cd android && ./gradlew testDebugUnitTest lintDebug

# A headless emulator on port 5580, waited for until it has booted. Stop it with `adb -s emulator-5580 emu kill`.
android-emulator avd="zk_pixel":
    #!/usr/bin/env bash
    set -euo pipefail
    log="${TMPDIR:-/tmp}/zirkular-emulator.log"
    nohup emulator -avd "{{avd}}" -port 5580 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect > "$log" 2>&1 &
    adb -s emulator-5580 wait-for-device
    until [ "$(adb -s emulator-5580 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 1; done
    echo "emulator-5580 is up (log: $log)"

# A screenshot of the emulator on port 5580 into android/captures/<name>.png (ignored by git).
android-shot name:
    mkdir -p android/captures
    adb -s emulator-5580 exec-out screencap -p > "android/captures/{{name}}.png"
    @echo "android/captures/{{name}}.png"

# Push relay (relay/): typecheck, unit tests and the deploy-script tests. Run `npm ci` in relay/ first; not part of verify.
relay-test:
    cd relay && npm run typecheck && npm test
    deploy/test_relay_scripts.sh

# Deploy the push relay to Cloudflare Workers on the host in ZIRKULAR_PUSH_RELAY_HOST (deploy.env), then check GET /.
relay-deploy:
    deploy/relay-deploy.sh

# Put SEAL_KEY (generated once) and FCM_SERVICE_ACCOUNT on the relay Worker. Run after relay-deploy.
relay-secrets:
    deploy/relay-secrets.sh
