# Zirkular: instructions for agents

A tracker for humans and agents: a Rust server (REST is the source of truth, MCP sits on top), a web app and an Android app.

## Read when relevant

- [PRODUCT.md](PRODUCT.md): scope, users and design direction, for a product or design question.
- [LAWS.md](LAWS.md): for a server change, the laws it touches. A change that breaks a law does not merge, and most laws have no test.
- [tools/scratch/README.md](tools/scratch/README.md): a throwaway server, pictures or an emulator.
- [.claude/skills/verify/SKILL.md](.claude/skills/verify/SKILL.md): to prove a change the way a user would, and the map of the main features.
- The README of the part you change (`android/`, `desktop/`, `tools/zk-auto/`), and `docs/deploy.md` for deploy scripts.

## Rules

- Build a feature for web, Android, REST and MCP in the same issue unless the issue marks one N/A: humans and agents get the same capability (Law 7; Law 6 stays human-only).
- Web and Android share capability and behavior, not pixels: the web follows Linear desktop, Android follows Linear Android.
- Agents see only tool descriptions, field docs and errors, so guidance goes there, and a small model given a one-line task must succeed.
- While you work, run only the tests you touch (`cargo test --test laws law_12`). Run `just check` once when the code is done.
- Do not run `just verify` or `PROPTEST_CASES=256` locally: agents share this host, and CI runs both.
- Tests in `deploy/` and `tools/` run only through `deploy/verify.sh`: run the one you touch, and list a new one there, or CI never runs it.
- Put each case in a test; on screen, show each changed surface once, plus what a test cannot see (layout, process death, a real network). Use `just scratch`, not a server or seed of your own.
- Before the PR, run `just complexity` and leave the code you touched simpler ([boyscout](.claude/skills/boyscout/SKILL.md)). Its limits change only with the owner's approval.
- Open the PR with [open-pr](.claude/skills/open-pr/SKILL.md): `## Visuals` has pictures or `No visuals: <why>`.
- Pushing `main`, merging, `just ship` and the deploy recipes need the owner's go: they change prod and shared data.
- This repository is public: use made-up data only, and look at each picture yourself before you attach it.
