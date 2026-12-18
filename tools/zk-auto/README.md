# zk-auto

No-LLM watcher that starts an agent session for each Zirkular issue assigned to the agent.
One agent is one harness profile with one Zirkular token; run one watcher per profile.
Hermes is the only harness so far. Python 3 and the standard library only: copy or clone it, and run `tools/zk-auto/zk-auto`.
Nothing in it assumes code: a project can be a house move or a company's books.

Board and token come from the profile: `ZIRKULAR_URL` and `ZIRKULAR_TOKEN`, from the process environment first, then the profile's `.env`.
Start it with `zk-auto --profile NAME watch`; `once` runs one pass, `status` shows what a pass would do and changes nothing.
It picks every issue that is assigned to the agent, in Todo, unclaimed and not paused, in every project the agent can see. `--project KEY` limits it, for tests.

Install it as a service (Linux, systemd user units):
`zk-auto install --profile NAME` checks the profile, the `hermes` executable, the two variables and the token (`GET /api/me`), writes `zk-auto@.service`, then enables `zk-auto@NAME`.
Follow it with `journalctl --user -u zk-auto@NAME -f`; add `loginctl enable-linger` to keep it after logout.
`zk-auto uninstall --profile NAME` stops it and removes the template when no profile uses it.
Without `systemctl --user`, install prints the command to run in the foreground.

Each issue is claimed first (session `hermes:KEY`, label `zk-auto`, 24 h), then a detached run starts the session titled `KEY`. If another watcher claimed it first, it is skipped.
Hermes projects match Zirkular projects by name, ignoring case and punctuation.
A project with a folder runs its sessions in the primary folder (`--in`).
A missing project is created on its first issue, with its own empty folder `<profile home>/zk-projects/<slug>`, so the session shows under that project in the desktop app.
A project someone made without a folder runs in the profile home and shows under Home; zk-auto logs one line about it.
An archived Hermes project is not matched: a new one is created.
Two Zirkular projects with the same name share one Hermes project.
The prompt names no one: it gives the claim, says to read the Zirkular skill from the zirkular MCP server, and sends decisions only a human can take to that human's inbox as a request.
Project know-how comes from the project's own folder (an `AGENTS.md`) and the agent's own skills. `--prompt-file FILE` swaps the template (`{key} {title} {project} {link} {board} {session} {label}`).

While a session waits on a person it keeps its claim and costs no slot. A comment, an answered request, a pause or a status change on that issue resumes the session with a digest. Events that arrive during a turn wait for it to end.
`--max-running N` (default 2) counts sessions on a turn plus sessions with a live background process that will notify them.
An issue in Done has its session archived once it is quiet.
If the harness exits non-zero, zk-auto releases the claim and comments on the issue.

State is in `<profile home>/cache/zk-auto/`: `feed.cursor`, and for each issue `prompt.md`, `pending.json`, `zk-auto.log`, `hermes.log`.
To try another board without touching the profile: `--url`, `--token-var NAME`, `--state-dir DIR`, `--title-prefix PREFIX`.
Other options: `--status` (repeatable), `--interval` (120 s), `--label`, `--model`, `--hermes`.
Exit codes: 0 ok, 1 local or usage error, 3 token rejected, 4 other API error. The token is never printed or logged.
Tests: `python3 tools/zk-auto/test_zk_auto.py` (a fake board, a fake `hermes`, a fake `systemctl`; no network).
