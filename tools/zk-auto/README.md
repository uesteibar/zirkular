# zk-auto

No-LLM watcher that starts an agent session for each Zirkular issue assigned to the agent.
One agent is one harness profile with one Zirkular token; run one watcher per profile.
Harnesses: Hermes (the default) and [T3 Code](#t3-code) (`--harness t3`); this page describes Hermes where they differ. Python 3 and the standard library only: copy or clone it, and run `tools/zk-auto/zk-auto`.
Nothing in it assumes code: a project can be a house move or a company's books.

Board and token come from the profile: `ZIRKULAR_URL` and `ZIRKULAR_TOKEN`, from the process environment first, then the profile's `.env`.
Start it with `zk-auto --profile NAME watch`; `once` runs one pass, `status` shows what a pass would do and changes nothing.
It picks every issue that is assigned to the agent, in Todo, unclaimed and not paused, in every project the agent can see. `--project KEY` limits it, for tests.

Install it as a service (Linux, systemd user units):
`zk-auto install --profile NAME` checks the profile, the `hermes` executable, the two variables and the token (`GET /api/me`), writes `zk-auto@.service`, then enables `zk-auto@NAME`.
Follow it with `journalctl --user -u zk-auto@NAME -f`; add `loginctl enable-linger` to keep it after logout.
`zk-auto uninstall --profile NAME` stops it and removes the template when no profile uses it.
Without `systemctl --user`, install prints the command to run in the foreground.

Each issue is claimed first (session `hermes:KEY`, label `zk-auto`, 24 h), then a detached run starts the session titled `KEY`. If another watcher claimed it first, it is skipped. Once the Hermes session id is known (a new session announces it; a resume already has it), zk-auto renews the claim with `url` = `hermes://open/<session id>?profile=<profile>`, which the issue panel shows as an "Open" link. Later renewals omit it and the server keeps it.
Hermes projects match Zirkular projects by name, ignoring case and punctuation.
A project with a folder runs its sessions in the primary folder (`--in`).
A missing project is created on its first issue, with its own empty folder `<profile home>/zk-projects/<slug>`, so the session shows under that project in the desktop app.
A project someone made without a folder runs in the profile home and shows under Home; zk-auto logs one line about it.
An archived Hermes project is not matched: a new one is created.
Two Zirkular projects with the same name share one Hermes project.
The prompt names no one: it gives the claim, says to read the Zirkular skill from the zirkular MCP server, and sends decisions only a human can take to that human's Decisions as a request. It also carries one rule for how to ask: a question about how something looks, moves or reads is shown (`variants` with an `image` or a `demo`, `compare`, `draft`), not asked as a plain `choice`, with the REST routes (`POST /api/attachments`, `POST /api/issues/{key}/requests`) for a session whose tool list lacks `ask_human` or `attach_file`. The wake prompt repeats it in one sentence.
Project know-how comes from the project's own folder (an `AGENTS.md`) and the agent's own skills. `--prompt-file FILE` swaps the template (`{key} {title} {project} {link} {board} {session} {label}`).

## Mentions and replies

A comment by someone else that mentions the agent, or replies to one of its comments (`mentions` or `reply_to_author` in the event), is answered. Description mentions are not comments and do not count.
- The agent holds the issue as `hermes:KEY`: the session wakes with a digest line that says who mentioned or replied and to answer with `reply_to`. Same as any wake, so a comment is never delivered twice.
- This member holds it for another session (`chat:...`): left alone, one log line.
- No claim, a stale one, or another member's: zk-auto starts the issue's session, or resumes the one titled `KEY`. It makes no claim. The session claims `hermes:KEY` itself only if it takes on the work, and answers even when the claim is refused (409).
- If such a turn fails and the session holds no claim, zk-auto posts one short comment on the issue (it could not answer, the exit code, where the log is), so the person who asked knows. A turn that does hold the claim keeps the older behaviour: release it and comment.
- These turns run outside `--max-running`. A mention that arrives during a live turn of that issue waits in `KEY/pending.json`. If the issue is started while a mention waits, the mention goes out as a wake after that turn.
- `status` lists `would answer mention KEY (by Name)`. When the issue later goes to Todo for the agent, the normal start resumes the same session by title. Done archives it as before.

## T3 Code

`--harness t3` runs each issue as a thread in [T3 Code](https://t3.codes), through the `t3 thread` commands. The T3 Code server must be running on this machine.
T3 Code has no profiles, so the profile is a folder you make, `~/.config/zk-auto/NAME/` (`$XDG_CONFIG_HOME` counts), with the two variables in `.env` and the projects in `t3.json`:

```json
{
  "projects": { "ZIR": "~/code/zirkular", "BLD": "~/admin/building" },
  "provider": "claudeAgent"
}
```

- `projects` maps a Zirkular project key to a folder of an existing T3 Code project. Nothing is created: an issue of a project that is not in the map is not claimed, and zk-auto logs it once.
- `provider` (optional) is the T3 Code provider instance for a `--model` or router answer that names none. T3 Code takes a model only with a provider; without one the project's default model runs. `reasoning` becomes the option `effort` (Claude) or `reasoningEffort` (Codex), and is left out for other providers.

The agent in T3 Code needs the zirkular MCP server with the same token as `.env`: zk-auto makes the claim, the thread works under it. A thread runs with the project's own permission settings.

`zk-auto install --profile NAME --harness t3` sets up the service, with the harness in a drop-in of that profile (`ZK_AUTO_HARNESS`). Pass `--harness t3` to `status` and `once` too, or set that variable.

What differs from Hermes:
- The session is `t3:KEY`; the thread is titled `KEY` and runs in the project folder, not in a worktree of its own. With `--max-running` above 1, two issues of one project share that folder, so tell the agents in `AGENTS.md` to make worktrees, or use 1.
- A start is `t3 thread start --wait`, a wake is `t3 thread send --wait`. The claim `url` is the thread's `https://app.t3.codes/...` link.
- A thread that waits for an answer in T3 Code itself is not woken, because the message would be taken as the answer. zk-auto logs it; the events go out after someone answers there.
- The `t3` CLI cannot archive a thread. The start prompt asks the agent to settle its thread when it moves the issue to Done. An issue that is reopened goes on in the same thread.
- While T3 Code is not running, passes fail and are retried: nothing is claimed and no event is lost.

## Router: a model and effort per issue

By default every new session uses `--model` or the profile's own model. `--router CMD` lets a command of yours choose, for each new session, from the issue itself, for example from its `complexity` (`trivial`, `mid`, `deep`, or none).
zk-auto runs `CMD` once, when a session starts, and never when it wakes a session that already exists: a session keeps the model it started with. A reopened issue gets a new session and is routed again.
`CMD` gets the issue as JSON on stdin: `key`, `title`, `description`, `project_key`, `project_name`, `labels`, `status`, `complexity` (`null` when unset).
It prints a JSON object on stdout with any of `model`, `provider`, `reasoning` (`none`, `minimal`, `low`, `medium`, `high`, `xhigh` or `max`), which become `hermes chat -m`, `--provider` and `--reasoning`. A key it leaves out falls back to `--model` or the profile's default.
It has 10 seconds. If it times out, exits non-zero or prints something that is not that JSON, zk-auto logs why, starts the session with the defaults anyway, and the issue is not held back.
Every start logs one line: `ZIR-3: complexity=deep → <model> <reasoning>`, or `→ profile default` (with the reason when the router failed). `zk-auto status` runs the router for every waiting issue and shows the same line, so the router must have no side effects. The start prompt does not mention the complexity.
The default of `--router` is `$ZK_AUTO_ROUTER`. `zk-auto install --profile NAME --router PATH` makes it per profile: a drop-in `zk-auto@NAME.service.d/router.conf` sets `ZK_AUTO_ROUTER` (the program as an absolute path) for that instance only, and the shared template stays router-free. Installing again without `--router`, or `uninstall`, removes the drop-in.

A router is any executable. This one maps the three values to a model and effort; edit the names to what your harness offers, and leave `{}` where the profile's default is right:

```python
#!/usr/bin/env python3
import json, sys

ROUTES = {
    "trivial": {"model": "SMALL-MODEL", "reasoning": "low"},
    "mid": {"model": "MEDIUM-MODEL", "reasoning": "medium"},
    "deep": {"model": "BEST-MODEL", "reasoning": "high"},
}
issue = json.load(sys.stdin)
print(json.dumps(ROUTES.get(issue["complexity"], {})))  # unset complexity: the profile's default
```

While a session waits on a person it keeps its claim and costs no slot. A comment, an answered request, a pause or a status change on that issue resumes the session with a digest. Events that arrive during a turn wait for it to end.
`--max-running N` (default 2) counts sessions on a turn plus sessions with a live background process that will notify them.
An issue in Done has its session archived once it is quiet.
If the harness exits non-zero, zk-auto releases the claim and comments on the issue.

State is in `<profile home>/cache/zk-auto/`: `feed.cursor`, and for each issue `prompt.md`, `pending.json`, `zk-auto.log`, `hermes.log` (or `t3.log`).
To try another board without touching the profile: `--url`, `--token-var NAME`, `--state-dir DIR`, `--title-prefix PREFIX`.
Other options: `--status` (repeatable), `--interval` (120 s), `--label`, `--model`, `--router`, `--harness`, `--hermes`, `--t3`.
Exit codes: 0 ok, 1 local or usage error, 3 token rejected, 4 other API error. The token is never printed or logged.
Tests: `python3 tools/zk-auto/test_zk_auto.py` (a fake board, a fake `hermes`, a fake `t3`, a fake `systemctl`; no network).
