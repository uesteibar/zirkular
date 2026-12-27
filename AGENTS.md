# Zirkular: instructions for agents

Read [PRODUCT.md](PRODUCT.md) for what Zirkular is and [LAWS.md](LAWS.md) for the rules
the code must keep.

## Tests: cheap here, complete in CI

Several agents share one host, so the full check belongs to CI.

- Before a PR, run `just check`: fmt, clippy, the Rust tests, web typecheck and tests.
- While you work, run only the law tests your change touches: `cargo test --test laws law_12`.
  `LAWS.md` says which laws have one.
- Do not run `just verify` or set `PROPTEST_CASES=256` locally. CI does both on the PR.
- The tests of the deploy scripts and `tools/` are not in `just check`: run the one your change
  touches (`deploy/verify.sh` lists them).

## Proof: tests for the cases, one run on screen

- Put every case in a test. On screen, show each surface you changed once, plus what a test
  cannot see: layout, the app killed by the system, a real network.
- For a throwaway server, pictures or an emulator, use `just scratch`
  ([tools/scratch/README.md](tools/scratch/README.md)). Do not write your own server, seed,
  sign-in or driver.
- Run `just check` once, when the code is done. After a rebase with no conflicts, push: CI
  checks the result.

## Surfaces: web, Android, REST and MCP have equal weight

- Zirkular has four surfaces: the web app, the Android app, the REST API and MCP.
  REST is the source of truth; MCP sits on top of it. None is secondary.
- By default, design and implement every feature for all four in the same issue.
  Do not ship one surface and leave the others for later.
- Two kinds of parity apply:
  - Human and agent (Law 7): same capability and result. The human-only commands
    in Law 6 stay human-only.
  - Web and Android: same capability and behavior, not the same pixels. Web follows
    Linear desktop, Android follows Linear Android.
- Shape UX and AX together. For agents, put the guidance in the tool description,
  the field docs and a teaching validation error. Prove it with a small model
  given only a one-line task.
- Every feature contract lists the four surfaces: done, N/A with a reason, or a
  follow-up issue linked with `relates`. An exception ("web only", "API only")
  needs the issue to say so explicitly.
- Work order: server, REST and MCP first. Web and Android follow in parallel,
  each blocked by the server part. A feature is Done when all surfaces ship.
- Briefs and mocks cover every surface: desktop and 390 px for the web, plus the
  Android screen.

## Boyscout: leave it simpler

- When the code is done and before you open a PR, follow
  [.claude/skills/boyscout/SKILL.md](.claude/skills/boyscout/SKILL.md): run `just complexity`, and leave
  the code you touched simpler than you found it. Run it again after a later change to code.
- Fix every failure: a new function over a limit, or one over a limit that you made worse. When you
  touched functions that were already over a limit, leave at least one of them simpler.
- Stop after three rounds. What is left goes in the PR under `## Checks` as "Known complexity", with the
  reason. That is the only way a PR goes out with a failure.
- The limits and what the tool leaves out are fixed. Changing them needs the owner's approval.

## Opening a PR

- Read [.claude/skills/open-pr/SKILL.md](.claude/skills/open-pr/SKILL.md) before you open
  one, and start the body from
  [.github/pull_request_template.md](.github/pull_request_template.md).
- A PR that changes what someone sees in the web app or the Android app shows it under
  `## Visuals`: screenshots, or a recording for motion and flows.
- Nothing to see, or skipping it on purpose: write `No visuals: <why>` there instead.
