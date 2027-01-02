set shell := ["bash", "-euo", "pipefail", "-c"]

default:
    @just --list

# The web app's locked dependencies (vite, tsc, vitest), installed on first use in a fresh checkout.
web-deps:
    test -x web/node_modules/.bin/vite || (cd web && npm ci)

# The complexity tool's locked grammars, installed on first use. No package's install script runs.
complexity-deps:
    @test -f tools/complexity/node_modules/.package-lock.json || (cd tools/complexity && npm ci --ignore-scripts >&2)

# Score the functions this branch touched against what they were on main (.claude/skills/boyscout).
[positional-arguments]
[no-exit-message]
complexity *args: complexity-deps
    @COMPLEXITY_CALLED_FROM={{quote(invocation_directory())}} node tools/complexity/cli.ts "$@"

# Server on a free port, plus Vite with a proxy to it. Dev home: ./.zirkular
dev: web-deps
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

# The cheap local check: fmt, clippy, the Rust tests (laws at 16 cases), web typecheck and tests.
check: web-deps
    cargo fmt --check
    cargo clippy --all-targets -- -D warnings
    cargo test
    cd web && npm run typecheck && npm test

# What CI runs on every PR, with PROPTEST_CASES=256. Leave it to CI; locally use `check`.
verify:
    deploy/verify.sh

# A git worktree under worktrees/<name> on a new branch, with web dependencies. Where the filesystem
# clones for free, it starts with the main checkout's dependency builds, so only the crate is built.
worktree name:
    git worktree add -b {{name}} worktrees/{{name}}
    tools/warm-worktree.sh worktrees/{{name}}

# Stop a worktree's scratch instances, then remove it with everything git ignores in it. Its branch
# stays. git refuses while it has uncommitted or untracked files.
worktree-rm name:
    cd worktrees/{{name}} && just scratch down
    git worktree remove worktrees/{{name}}

# Release binary with the web app embedded.
build: web-deps
    cd web && npm run build
    cargo build --release

# Check the Bend proofs of the core laws (needs Bend 2 at ~/.bend/bin; see bend/REPORT.md)
bend:
    cd bend && BEND_NO_TELEMETRY=1 ~/.bend/bin/bend PROOF.bend && BEND_NO_TELEMETRY=1 ~/.bend/bin/bend model.bend

# Rehearses on pre, then deploys prod with backup, health check and automatic rollback.
# The only path to prod: a clean main equal to origin/main with a green CI verify run. It deploys the
# binary CI published for that commit: no tests and no build here.
ship:
    deploy/ship.sh

# Swap back to the previous binary (zirkular.prev), restart and check health.
rollback env="prod":
    deploy/rollback.sh {{env}}

# Build and deploy the current checkout to pre (dev, volatile data); refuses while the ship lock is held
deploy-pre:
    deploy/pre.sh deploy

# Replace the pre database with a copy of prod (drops sessions, tokens, codes); refuses while the ship lock is held
pre-reset:
    deploy/pre.sh reset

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

# A throwaway server on demo data, pictures of it, and an emulator signed in to it. Alone, it prints its commands.
[positional-arguments]
[no-exit-message]
scratch *args:
    @node tools/scratch/cli.ts "$@"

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

# The public site (site/) into site/dist/, building the web app first when its build is missing or old. Run `npm ci` in web/ first.
site-build:
    node site/build.mjs

# Build the public site and deploy it to Cloudflare Workers on the host in ZIRKULAR_SITE_HOST (deploy.env), then check GET /.
site-deploy:
    deploy/site-deploy.sh

# The desktop app (desktop/): a window around a Zirkular server. It has its own Cargo workspace and is not part of verify.
desktop-dev:
    cd desktop && cargo run --locked --features custom-protocol

# Desktop format, lint and unit tests, as the Desktop workflow runs them. The updater is only in the Mac
# release, so it gets its own lint pass.
desktop-test:
    cd desktop && cargo fmt --check && cargo clippy --all-targets --locked -- -D warnings && cargo clippy --all-targets --features updater --locked -- -D warnings && cargo test --features updater --locked
    desktop/release/test.sh

# Compile and lint the Mac-only code from Linux, without linking. Needs clang and
# `rustup target add aarch64-apple-darwin`.
[linux]
desktop-lint-mac:
    cd desktop && CC_aarch64_apple_darwin=clang cargo clippy --all-targets --target aarch64-apple-darwin --locked -- -D warnings
    cd desktop && CC_aarch64_apple_darwin=clang cargo clippy --all-targets --target aarch64-apple-darwin --features updater --locked -- -D warnings

# The Tauri CLI that makes the Mac bundle, at desktop/target/tools.
[macos]
desktop-tauri-cli:
    cargo install tauri-cli --version 2.13.1 --locked --root desktop/target/tools

# Release binary at desktop/target/release/zirkular-desktop. Needs webkit2gtk-4.1.
[linux]
desktop-build:
    cd desktop && cargo build --release --locked --features custom-protocol

# Zirkular.app under desktop/target/release/bundle/macos, signed ad hoc unless APPLE_SIGNING_IDENTITY is set.
[macos]
desktop-build: desktop-tauri-cli
    cd desktop && APPLE_SIGNING_IDENTITY="${APPLE_SIGNING_IDENTITY:--}" target/tools/bin/cargo-tauri build --bundles app -- --locked

# Build and install for this user: binary, launcher entry and icon under ~/.local.
[linux]
desktop-install: desktop-build
    install -Dm755 desktop/target/release/zirkular-desktop "$HOME/.local/bin/zirkular-desktop"
    install -Dm644 desktop/icons/icon-512.png "$HOME/.local/share/icons/hicolor/512x512/apps/zirkular-desktop.png"
    # An older install put the old mark here as an SVG, which a launcher would pick over the PNG.
    rm -f "$HOME/.local/share/icons/hicolor/scalable/apps/zirkular-desktop.svg"
    touch "$HOME/.local/share/icons/hicolor"
    mkdir -p "$HOME/.local/share/applications"
    sed "s|@BIN@|$HOME/.local/bin/zirkular-desktop|" desktop/zirkular-desktop.desktop > "$HOME/.local/share/applications/zirkular-desktop.desktop"
    # Best effort, and last: a stale icon cache only delays the new icon (the touch above already marks it stale).
    if [ -f "$HOME/.local/share/icons/hicolor/icon-theme.cache" ] && command -v gtk-update-icon-cache >/dev/null; then gtk-update-icon-cache -qtf "$HOME/.local/share/icons/hicolor" || echo "Could not rebuild the icon cache in ~/.local/share/icons/hicolor; the launcher picks up the new icon once it notices the cache is stale."; fi

# Build and copy Zirkular.app to /Applications, replacing the one there.
[macos]
desktop-install: desktop-build
    rm -rf /Applications/Zirkular.app
    ditto desktop/target/release/bundle/macos/Zirkular.app /Applications/Zirkular.app
