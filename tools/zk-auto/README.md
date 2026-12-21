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

## Harness adapters

A template:

```python
#!/usr/bin/env python3
"""A harness adapter for zk-auto. This toy keeps its sessions in a JSON file and runs no agent."""
import json, re, sys, time
from pathlib import Path

STORE = Path.home() / ".toy-harness.json"


def load():
    return json.loads(STORE.read_text()) if STORE.exists() else []


def describe(call):
    return {"name": "Toy", "claim_prefix": "toy", "parallel_safe": True, "can_archive": True}


def sessions(call):
    key = re.compile(re.escape(call.get("prefix", "")) + f"(?:{call.get('key_re', '')})")
    return {"sessions": [s for s in load() if s["title"] in call.get("titles", []) or key.fullmatch(s["title"])]}


def turn(call, sid):
    """Run one turn and wait until it ends. Log on stderr: stdout is for the records."""
    print(f"{sid} would work on: {call['prompt']}", file=sys.stderr)
    return {"outcome": "ended"}


def run(call):
    sid = call["session"] or f"toy-{time.time_ns()}"
    if not call["session"]:
        STORE.write_text(json.dumps(load() + [{"id": sid, "title": call["title"], "started": time.time(),
                                               "background": False, "asking": False}]))
    print(json.dumps({"session": sid, "url": f"https://toy.example/{sid}"}), flush=True)
    return turn(call, sid)


def archive(call):
    STORE.write_text(json.dumps([s for s in load() if s["id"] != call["session"]["id"]]))
    return {"archived": True}


def where(call):
    return {"text": f"a new toy session for {call['project']['name']}"}


if __name__ == "__main__":
    verb, call = sys.argv[1], json.load(sys.stdin)
    verbs = {"describe": describe, "sessions": sessions, "run": run, "archive": archive, "where": where}
    if call["contract"] != 1 or verb not in verbs:
        print(f"this adapter has no verb {verb!r} in contract {call['contract']}", file=sys.stderr)
        sys.exit(2)
    print(json.dumps(verbs[verb](call)))
```

## Usage limit

A model usage limit does not fail a turn.
When the harness exits non-zero, zk-auto reads the last stream-json `result` record of the turn. It is a limit when `text` or `error` says HTTP 429, "rate limit", "rate-limited", "usage limit" or "spend limit". Other non-zero exits keep the rule above: release the claim and comment.
- The issue keeps its claim. zk-auto comments once: `Usage limit reached (resets HH:MM). zk-auto keeps the claim and runs this turn again then.` With no reset time known: `... and tries again in 15 min.` A retry that hits the limit again posts nothing.
- The reset time is `failure_resets_at` (an epoch) if the record has it, else the "(in 1h 01m)" of Hermes's "Limit resets at HH:MM (in 1h 01m)." sentence, else the next HH:MM in local time. zk-auto adds one minute to a reset time it was given, so the first retry does not meet a provider whose reset lags. The comment shows the provider's time. That sentence is Hermes's own wording, not a documented contract: if Hermes changes it, zk-auto falls back to the backoff. With no reset time the wait is 15 min, then 30, 60, then 120 min each time.
- The whole profile waits. Until the wait ends zk-auto starts nothing, wakes nothing and answers no mention, because those turns would hit the same limit. It still reads the feed (events pile up in each issue's `pending.json`), archives Done sessions and renews the claim of a waiting issue once it has less than half of its 24 h left (each renewal is an event on the issue), so a limit that lasts days never lets the claim lapse.
- The prompt of the turn is saved as `KEY/retry-prompt.md`, with `KEY/retry.json`. When the wait ends, the first pass runs that turn again before any wake or new start. It takes a slot like a wake, resumes the same session (or starts it, if the first turn never got one) and adds a digest of the events that came in meanwhile. If it hits the limit again, the wait is extended.
- A turn that only answers a mention (no claim) waits the same way, with no claim and no slot. Its mention is answered after the wait.
- A paused issue keeps its retry until it is resumed. An issue moved to Done, Canceled or Backlog, or one that no longer holds this session's claim, loses it, with one log line. The profile wait still lasts until its time.
- `limit.json` in the state dir holds the wait (`until`, `reason`, `attempt`, `key`, who was told). It survives a watcher restart. It goes away once the retried turns ended without a new limit.
- The log has one line when a wait starts, when it is extended and when it ends. `zk-auto status` shows `usage limit: waits until HH:MM (attempt N, hit on KEY)` and the retries it would run, and changes nothing.

State is in `<profile home>/cache/zk-auto/`: `feed.cursor`, `limit.json` during a usage limit, and for each issue `prompt.md`, `pending.json`, `retry.json`, `retry-prompt.md`, `zk-auto.log`, `hermes.log`.
To try another board without touching the profile: `--url`, `--token-var NAME`, `--state-dir DIR`, `--title-prefix PREFIX`.
Other options: `--status` (repeatable), `--interval` (120 s), `--label`, `--model`, `--router`, `--hermes`.
Exit codes: 0 ok, 1 local or usage error, 3 token rejected, 4 other API error. The token is never printed or logged.
Tests: `python3 tools/zk-auto/test_zk_auto.py` (a fake board, a fake `hermes`, a fake `systemctl`; no network).
