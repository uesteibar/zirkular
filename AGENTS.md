# Zirkular: instructions for agents

Read [PRODUCT.md](PRODUCT.md) for what Zirkular is and [LAWS.md](LAWS.md) for the rules
the code must keep. `just verify` runs what CI runs.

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

## Opening a PR

- Read [.claude/skills/open-pr/SKILL.md](.claude/skills/open-pr/SKILL.md) before you open
  one, and start the body from
  [.github/pull_request_template.md](.github/pull_request_template.md).
- A PR that changes what someone sees in the web app or the Android app shows it under
  `## Visuals`: screenshots, or a recording for motion and flows.
- Nothing to see, or skipping it on purpose: write `No visuals: <why>` there instead.
