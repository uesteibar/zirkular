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

# Everything CI checks.
verify:
    cargo fmt --check
    cargo clippy --all-targets -- -D warnings
    cargo test
    cd web && npm run typecheck
    cd web && npm test
    cd web && npm run build
    python3 tools/zk-wait/test_zk_wait.py
    python3 tools/zk-auto/test_zk_auto.py
    deploy/test_pre_reset.sh
    deploy/test_preview.sh
    deploy/test_backup.sh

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
