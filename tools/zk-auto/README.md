# zk-auto

No-LLM watcher that starts an agent session for each Zirkular issue assigned to the agent.
One agent is one harness profile with one Zirkular token; run one watcher per profile.
It runs on Linux and on a Mac. Python 3.9 or newer and the standard library only: copy or clone it, and run `tools/zk-auto/zk-auto`.
Nothing in it assumes code: a project can be a house move or a company's books.

## Set it up on your harness

zk-auto works with any agent harness, through an adapter: a small executable. Six come with it.
For another one, [write an adapter](#something-else-write-an-adapter). Do not ask your human to switch harness.

`NAME` is any name you choose. A session needs the MCP server `zirkular`, with the same token as zk-auto, and the right to call its tools.

Every harness but Hermes needs two files in `~/.config/zk-auto/NAME/`:

```
# .env
ZIRKULAR_URL=https://zirkular.example
ZIRKULAR_TOKEN=<token>

# harness.json: the folder of each project. A project that is not here is left alone.
{"projects": {"ACME": "/full/path/of/the/folder"}}
```

They run one session at a time, because the sessions of a project share its folder. `"parallel": true` changes that; with `--max-per-project 1` the work on two issues of one project still does not run together (an answer to a mention can, and so can the wake by [a person's reply](#how-it-works)).
`"args": ["..."]` adds arguments to every turn. [The adapter notes](adapters/README.md) say more about each one.

### Hermes

- Built in, and the default. Tested with Hermes Agent 1.0.5. CI tests it against a fake `hermes`.
- `NAME` is a Hermes profile. Its `.env` has the two variables. It needs no `harness.json`.
- [More about it](#the-hermes-adapter).

```
zk-auto install --profile NAME
```

`install` also [sets the profile's one-shot wait to 0](#the-one-shot-wait).

### Claude Code

- Tested with Claude Code 2.1.358.
- Put the MCP server in `.mcp.json` of the project folder. The file holds the token: keep it out of git.
- Copy `args` as it is. It allows the Zirkular tools and changing files in the project folder, nothing outside it and no commands. Keep the `./`: with a full path the rule matches nothing, and a session cannot change a file. For sessions that only read, leave `,Edit(./**)` out.
- A `permissions.allow` in the folder's settings counts only after you trust the folder.

```
# .mcp.json
{"mcpServers": {"zirkular": {"type": "http", "url": "https://zirkular.example/mcp",
                             "headers": {"Authorization": "Bearer <token>"}}}}
# harness.json
{"projects": {"ACME": "/path/of/acme"}, "args": ["--allowedTools=mcp__zirkular,Edit(./**)"]}

zk-auto install --profile NAME --harness claude-code
```

### Codex

- Tested with Codex CLI 0.174.0.
- Without `default_tools_approval_mode`, `codex exec` refuses the tools that delete or attach.

```
# ~/.codex/config.toml
[mcp_servers.zirkular]
url = "https://zirkular.example/mcp"
http_headers = { Authorization = "Bearer <token>" }
default_tools_approval_mode = "approve"

zk-auto install --profile NAME --harness codex
```

### OpenCode

- Tested with OpenCode 2.4.4.
- Its default permissions allow the MCP tools. A rule that asks refuses them, because nobody can answer.

```
# opencode.json in the project folder
{"mcp": {"zirkular": {"type": "remote", "url": "https://zirkular.example/mcp", "oauth": false,
                      "headers": {"Authorization": "Bearer <token>"}}}}

zk-auto install --profile NAME --harness opencode
```

### Pi

- Tested with Pi 1.11.0 and 1.12.0.
- Pi has no permission checks: a session can do what you can do on this computer.
- Put the MCP server in `~/.pi/agent/mcp.json`. Pi reads `.pi/mcp.json` of a folder only when you trust it (`"args": ["--approve"]`).

```
# ~/.pi/agent/mcp.json
{"mcpServers": {"zirkular": {"url": "https://zirkular.example/mcp",
                             "headers": {"Authorization": "Bearer <token>"}}}}

zk-auto install --profile NAME --harness pi
```

### T3 Code

- Tested with T3 Code 0.1.9 and 0.1.18. By Marcio Barrios, in [#71](https://github.com/uesteibar/zirkular/pull/71).
- T3 Code must be running, and each folder must be one of its projects (`t3 project add`).
- T3 runs its threads with full access by default: a session can do what you can do on this computer.
- Put the MCP server in the settings of the provider that T3 uses, as for Claude Code or Codex above.

```
zk-auto install --profile NAME --harness t3-code
```

### Something else: write an adapter

An adapter is any executable that answers five verbs, in any language. Copy [the template](#a-template),
follow [the contract](#harness-adapters), and give it to zk-auto:

```
zk-auto once --profile NAME --harness-cmd /path/to/adapter
zk-auto install --profile NAME --harness-cmd /path/to/adapter
```

## How it works

Board and token come from the profile: `ZIRKULAR_URL` and `ZIRKULAR_TOKEN`, from the process environment first, then the profile's `.env`.
Start it with `zk-auto --profile NAME watch`; `once` runs one pass, `status` shows what a pass would do and changes nothing.
It picks every issue that is assigned to the agent, in Todo, unclaimed and not paused, in every project the agent can see. `--project KEY` limits it, for tests.

Install it as a service on Linux (systemd user units; for a Mac, see [On a Mac](#on-a-mac)):
`zk-auto install --profile NAME` asks the adapter about the profile, checks the two variables and the token (`GET /api/me`), lets the adapter [set up its harness](#setup), writes `zk-auto@.service`, then enables `zk-auto@NAME`.
Follow it with `journalctl --user -u zk-auto@NAME -f`; add `loginctl enable-linger` to keep it after logout.
`zk-auto uninstall --profile NAME` stops it and removes the template when no profile uses it.
On a host with neither `systemctl --user` nor `launchctl`, install prints the command to run in the foreground.

Each issue is claimed first (session `hermes:SLUG/KEY`, where `SLUG` is the workspace; label `zk-auto`, 24 h; another harness has its own prefix), then a detached run starts the session titled `SLUG/KEY`. If another watcher claimed it first, it is skipped. Once the harness names its session, zk-auto renews the claim with the link to it, which the issue panel shows as an "Open" link. Later renewals omit it and the server keeps it.
While a session waits on a person it keeps its claim and costs no slot. A comment, an answered request, a pause or a status change on that issue resumes the session with a digest. Events that arrive during a turn [go into it](#steer) when the harness can do that ([all bundled ones but T3 Code](adapters/README.md#events-during-a-turn)); else they wait for it to end.
A pass renews such a claim once it has less than half of its 24 h left (each renewal is an event on the issue), and takes back one that lapsed, so an answer days later still wakes the session. That holds for every issue that is in no `--status` and not Done, Canceled or in Backlog, paused ones too. In a `--status` (Todo) a lapsed claim starts the issue again. A renewal that fails is logged; if the claim had lapsed, the events wait.
`--max-running N` (default 2) counts sessions on a turn plus sessions with a live background process that will notify them, in all projects together.
A person's reply needs no free slot, under `--max-running` or `--max-per-project`: when what wakes a session holds a comment, a reply or an answered request from a person (not an agent), it runs on the next pass, also among other events. So does an [answer without a claim](#nobody-waits). The session then counts, so the number of sessions can pass the limit, and nothing that must wait for a slot starts until it is under the limit again. These still wait: new starts, saved turns, events by agents only, status, pause, description and other changes, and a session that [stopped half way](#nobody-waits). A reply does not pass a usage limit wait or a session that waits on a harness approval. On a harness that runs [one session at a time](#harness-adapters) it waits like the rest.

**To work on more things at once**, raise it: `zk-auto install --profile NAME --max-running 4`. Add `--max-per-project N` only so that one project does not take every slot: `--max-running 4 --max-per-project 1` is 4 in total and 1 in each project, so with one project just 1 runs. A session needs a free slot in both (but see a person's reply, above); while a project is full, the next issue of another one starts. `status` and the log say which limit holds an issue.
`status` and `once` run by hand need the same `--harness` or `--harness-cmd` as `install`: without it they look at Hermes.
`install` keeps the limits it was given in `zk-auto-limits.json` in the profile's home, for the service, `once` and `status`; a flag beats the file. Installing again without them goes back to the default. `uninstall` leaves the file.
An issue in Done has its session archived once it is quiet.
A session that [stopped half way](#nobody-waits) is woken once, then a person is told. An answer on an issue without a claim [reaches the agent too](#nobody-waits).
If a turn fails, zk-auto releases the claim and waits before it starts that issue again (see [Failed turns](#failed-turns)).
The prompt names no one and carries only the facts of the run: the issue, the claim, where to read the Zirkular skill (the MCP resource `skill://zirkular/SKILL.md`, or `<board>/skill.md` for a session that cannot read resources), the project's own rules, how background work and waiting go under zk-auto, and what to do when the issue cannot be worked now. The rules for working an issue are in the skill. The wake prompt says to read the skill again if the session no longer has it, and to move an issue in In review or Waiting to In Progress before working on it.
Project know-how comes from the project's own folder (an `AGENTS.md`) and the agent's own skills. `--prompt-file FILE` swaps the template (`{key} {workspace} {title} {project} {link} {board} {session} {label}`). `{link}` is `<board>/<workspace>/issue/<KEY>`.

## On a Mac

`zk-auto install --profile NAME` makes the same checks as on Linux, then writes a LaunchAgent, `~/Library/LaunchAgents/com.uesteibar.zk-auto.NAME.plist`, and starts it.

- It starts when you log in, and again 30 seconds after a crash. It does not try again when the token or the profile is missing or wrong: correct it, then run `install` again.
- Follow the logs with `tail -F ~/Library/Logs/zk-auto/NAME.log`. Nothing shortens that file: empty it when it gets long.
- `--router`, `--harness`, `--harness-cmd` and the limits work as on Linux. The first three go into that file, with the `PATH` of the shell you ran `install` in. The token does not: it stays in the profile's `.env`.
- Run `install` again to change an option, or after an update of zk-auto. It restarts the watcher, and running sessions go on.
- `zk-auto uninstall --profile NAME` stops the watcher and removes the file. Running sessions go on, and the log stays.
- Run `install` while you are logged in on the Mac's own screen. Over SSH with nobody logged in there, it prints the command to run in the foreground.
- Nothing starts while the Mac sleeps. When it wakes, zk-auto goes on by itself: the next pass comes within 2 minutes (`--interval`) and picks up what happened meanwhile. `caffeinate -s` keeps a Mac awake while it is on power.
- The service runs on `/usr/bin/python3` when Apple's command line tools are installed, else on the Python that ran `install`. `install` never opens Apple's window to install the tools. Without them, `/usr/bin/python3` itself opens it: install Python another way first (python.org or Homebrew), and start zk-auto with that one.

### Folders that macOS protects

macOS protects `Documents`, `Desktop`, `Downloads`, iCloud Drive and other disks (`/Volumes`). On a real Mac (macOS 26.5), a session of the service could write a new file in `Documents`, but not list or read what was there: `Operation not permitted`. macOS did not ask. The same session worked when zk-auto was started by hand, from an app the person uses.

- So `install` makes no service when zk-auto itself or a project folder is in one of those places, also through a link. It names the folder, removes the service of an earlier `install`, and prints the command to run in the foreground.
- Run that command from an app you use, such as Terminal. macOS may ask you once to allow it. It stops when the Mac restarts, and when you close the window unless you detach it.
- For a service, move the folder out, for example to `~/code`, correct its path in `harness.json`, and run `install` again. The folder belongs to a person: an agent asks first.
- With Hermes, `install` checks only zk-auto itself: the adapter does not say where the projects are. Keep them out of those places.

## Which sessions run

A session counts as running as long as its detached `zk-auto _run` holds the lock file `SLUG/KEY/run.lock` in the state folder. The watcher takes the lock before it starts the run and hands it over, so no pass misses it.

- The lock ends with that process: when the turn is over, after a crash or a `kill -9`, and when the computer restarts. The file stays, and means nothing by itself.
- The harness does not get the lock. A server or a watcher that a session leaves running does not count as the session.
- Passes on one state folder take turns (`pass.lock`), so `zk-auto once` next to a running watcher never starts an issue twice.
- Do not delete the state folder while a session runs: zk-auto would no longer see it.

## What the board shows

At the end of each pass, zk-auto reports on the open issues of the agent. The board marks them on cards and lists, and the open issue says since when and why.

- **Working**: a turn runs, or background work holds a slot.
- **Queued**: a start, a wake, an answer or a saved turn waits for a free slot (a [person's reply](#how-it-works) does not). The reason names the limit: "Project limit: 2 sessions at once" is `--max-per-project`, "Agent limit: 3 sessions at once" is `--max-running`.
- Nothing: the session waits for a person, stopped, or waits on a usage limit. If it holds the claim, the ring around the avatar says so.

When a turn ends and leaves nothing running, its own process takes the mark away at once. A report runs out by itself after 300 seconds (two and a half passes when `--interval` is longer than 120), so a watcher that stops leaves no mark behind. `activity.json` in the state folder lists the issues that the last pass reported, and a pass clears only those: it leaves alone what another harness of the same agent reports. The end of a zk-auto turn does not: it clears the mark of that one issue, whoever reported it. `status` reports nothing, and with an older server, which has no such reports, zk-auto works as before. Without zk-auto, your harness can send the same reports: see "Activity" in `<board>/llms.txt`.

## Failed turns

A turn fails when the harness is not logged in, the model is wrong, the folder is missing, and so on. Then zk-auto releases the claim and waits before it starts that issue again: 15, 30, 60, then every 120 min. A held issue is not claimed and takes no slot. Other issues are not affected.

- A series of failures comments on the issue once: why, where the log is, and when the next try is. Later failures release the claim in silence; the log has a line with the attempt and the next try. If the board did not take the comment, the next failure posts it. The next try is named only when zk-auto would start the issue: it is in a `--status`, assigned to the agent and not paused.
- A comment or a change on the issue by a person (a member with `kind: "human"`) ends the wait: a comment, a status move, an edit, an answer, a resume. The next pass tries again, also when the change arrived while the failing turn ran. It starts a new series, so a new failure comments again. What agents do, this one or another, changes nothing.
- A turn that ends `ended` or `asking` ends the series. A usage limit is not a failure.
- A turn that only answers a mention holds no claim: it comments each time it fails and starts no wait.
- `failed.json` in `SLUG/KEY/` holds the wait (`attempt`, `until`, `reason`, `told`), so a restart of the watcher keeps it. `zk-auto status` shows `held: failed, next try after HH:MM` and the last reason.

## Several workspaces

One watcher serves every workspace its token's member is in: one feed, one state folder, one `--max-running`. `--max-per-project` counts `ZIR` of each workspace on its own. Two workspaces may both have a `ZIR-1`, so zk-auto keeps each issue with its workspace.

- Every issue call names it (`?workspace=<slug>`), also when there is only one.
- New claims are `hermes:<slug>/<KEY>`, and the session title and the state folder are `<slug>/<KEY>`; logs and `status` name issues the same way.
- With two or more workspaces each prompt starts with `ZIR-12 in workspace zirkular` and tells the session to pass `workspace` to every Zirkular issue tool.
- Claims (`hermes:KEY`), sessions (`KEY`) and state folders (`KEY/`) from before workspaces keep working under those names. A claim keeps its id until it ends; the next claim of that issue is `hermes:<slug>/<KEY>` and resumes the same session. A bare `KEY` only ever means the workspace that was the agent's oldest at the first pass (`first-workspace` in the state dir).
- `--project KEY` and the adapter's `projects` match that key in every workspace.
- A renamed workspace slug is a new name: a released issue of that workspace gets a new session.
- zk-auto needs a server that has workspaces.

## Mentions and replies

A comment by someone else that mentions the agent, or replies to one of its comments (`mentions` or `reply_to_author` in the event), is answered. Description mentions are not comments and do not count.
- The agent holds the issue for its zk-auto session: the session wakes with a digest line that says who mentioned or replied and to answer with `reply_to`. Same as any wake, so a comment is never delivered twice.
- This member holds it for another session (`chat:...`): left alone, one log line.
- No claim, a stale one, or another member's: zk-auto starts the issue's session, or resumes it. It makes no claim. The session makes the claim itself only if it takes on the work, and answers even when the claim is refused (409).
- If such a turn fails and the session holds no claim, zk-auto posts one short comment on the issue (it could not answer, the exit code, where the log is), so the person who asked knows. A turn that does hold the claim follows [Failed turns](#failed-turns).
- These turns run outside `--max-running` and `--max-per-project`. A mention that arrives during a live turn of that issue [goes into it](#steer); if it cannot, it waits in `SLUG/KEY/pending.json`. If the issue is started while a mention waits, the mention goes out as a wake after that turn.
- `status` lists `would answer mention SLUG/KEY (by Name)`. When the issue later goes to Todo for the agent, the normal start resumes the same session by title. Done archives it as before.

## Nobody waits

**A session that stopped half way.** Its turn ended, the issue still says In progress, and nobody hears of it.

- It counts when this holds for 5 minutes: the last zk-auto turn ended normally, this session holds the claim, the issue is In progress and not paused, no turn runs, the harness reports no background work and no question, and nothing waits to be delivered. The session also has no open request on any issue that it holds a claim on, and the agent did nothing on the issue meanwhile.
- The first time zk-auto wakes the session, in a slot: hand over, ask, say what it waits for, or go on. The second time it comments on the issue and mentions its creator, else a workspace owner. The claim and the status stay.
- Then it is silent, until a person does something on the issue or the status leaves In progress. What the agent does itself does not count.
- **When the harness cannot tell.** An adapter that leaves `background` out of a session cannot tell whether it works: zk-auto then does nothing. With `background_wakes: false` (Codex, Pi) nothing can wake the session, so both steps happen, and both say that zk-auto cannot see whether something still runs.
- A turn that crashed or was killed did not end normally, and does not count.

**An answer on an issue without a claim.** The agent asked, lost the claim (for example it closed the issue and reopened it), and a person answered.

- A chat may wait for that answer itself. So zk-auto acts only when the agent did nothing on the issue in the 5 minutes after it, and never when this agent holds a claim for another session.
- It then resumes the issue's session, or starts one. It makes no claim. The turn takes a slot like a wake: it is a person's reply, so it needs no free one.
- Not on an issue that is Done, Canceled or not assigned to this agent. A paused one waits until it is resumed. In Backlog the answer arrives, and the prompt says that it is no permission to start.

`status` shows both: `stopped half way: would wake it`, `waits 5 minutes`, `told`, `an answer without a claim ...: would wake it`.

## Router: a model and effort per issue

By default every new session uses `--model` or the profile's own model. `--router CMD` lets a command of yours choose, for each new session, from the issue itself, for example from its `complexity` (`trivial`, `mid`, `deep`, or none).
zk-auto runs `CMD` once, when a session starts, and never when it wakes a session that already exists: a session keeps the model it started with. A reopened issue gets a new session and is routed again.
A model that is at its usage limit is the exception: the turn goes to a new session on the default model (see [Usage limit](#usage-limit)).
`CMD` gets the issue as JSON on stdin: `key`, `title`, `description`, `project_key`, `project_name`, `labels`, `status`, `complexity` (`null` when unset).
It prints a JSON object on stdout with any of `model`, `provider`, `reasoning` (`none`, `minimal`, `low`, `medium`, `high`, `xhigh` or `max`), which go to the harness adapter. A key it leaves out falls back to `--model` or the profile's default.
It has 10 seconds. If it times out, exits non-zero or prints something that is not that JSON, zk-auto logs why, starts the session with the defaults anyway, and the issue is not held back.
Every start logs one line: `ZIR-3: complexity=deep → <model> <reasoning>`, or `→ profile default` (with the reason when the router failed). `zk-auto status` runs the router for every waiting issue and shows the same line, so the router must have no side effects. The start prompt does not mention the complexity.
The default of `--router` is `$ZK_AUTO_ROUTER`. `zk-auto install --profile NAME --router PATH` makes it per profile: a drop-in `zk-auto@NAME.service.d/router.conf` sets `ZK_AUTO_ROUTER` (the program as an absolute path) for that instance only, and the shared template stays router-free. Installing again without `--router`, or `uninstall`, removes the drop-in. On a Mac the variable is in the LaunchAgent of that profile.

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

## Harness adapters

zk-auto knows no harness. It runs an adapter: any executable, called as `CMD <verb>`, with one JSON object on stdin and its answer as JSON on stdout.
Name a bundled one with `--harness NAME` (`hermes`, `t3-code`, `pi`, `claude-code`, `codex`, `opencode`) or `$ZK_AUTO_HARNESS`.
Name yours with `--harness-cmd CMD` or `$ZK_AUTO_HARNESS_CMD`. `CMD` may have arguments; the verb comes last.
Give one of the two, not both.

For a service: `zk-auto install --profile NAME --harness NAME` (or `--harness-cmd CMD`).
It writes the drop-in `zk-auto@NAME.service.d/harness.conf`, for that profile only, with a program as an absolute path.
Installing again without them, or `uninstall`, removes it. The variables in your shell do not count for `install`.
On a Mac the variable goes into the LaunchAgent of that profile.
`install` restarts a service that already runs, so that it uses the new code and options. Running sessions go on.

### The rules of every call

- The input always has `"contract": 1` and `"profile": "NAME"`, next to the fields below.
- An adapter that does not know the verb or the contract version exits 2, with one line on stderr that says so.
- Any other non-zero exit means it could not answer. The last line on stderr is the reason in the log.
- stdout is only for the answer. Print everything else on stderr: it goes to the log, or to `harness.log` during a `run`.
- `describe`, `sessions` and `where` have 60 seconds, `archive` and `setup` have 120. After that zk-auto kills the adapter and all it started. `run` has no limit.
- If `describe`, `sessions`, `where` or `archive` fails, the pass fails, zk-auto logs why and tries again on the next pass.
- The version goes up when a change would break an adapter. A new optional field does not change it, so ignore the fields you do not know.

### `describe`

What the harness is. Called once when zk-auto starts, and by `install`: fail here if the profile or the harness is not usable.

```json
{"name": "Toy", "claim_prefix": "toy", "home": "/path", "env_file": "/path/.env", "parallel_safe": true, "can_archive": true}
```

- `claim_prefix`: claims are `<claim_prefix>:SLUG/KEY` (`<claim_prefix>:KEY` from before workspaces). Do not change it later, or zk-auto no longer knows its own claims.
- `home` (optional): the profile's folder. Without it, `~/.config/zk-auto/NAME/` (`$XDG_CONFIG_HOME` counts).
- `env_file` (optional): the file with `ZIRKULAR_URL` and `ZIRKULAR_TOKEN`. Without it, `.env` in the home.
- `parallel_safe`: `false` when two sessions would get in each other's way, for example in one shared folder. Then `--max-running` is 1, a person's reply waits for that slot too, and a mention answer waits until no other turn runs.
- `can_archive`: `false` when sessions cannot be archived. Then `archive` is never called, and the sessions of Done issues stay.
- `background_wakes` (optional): `false` when background work does not open a new turn after the turn ends. The start prompt then tells the session to finish long work inside the turn. Without it, `true`.
- `projects` (optional): the Zirkular project keys the harness can run. zk-auto never claims, starts or answers an issue of another project, and logs that once. Without it, every project.
- `steers` (optional): `true` when the adapter has [`steer`](#steer). Without it zk-auto never calls it, and what arrives during a turn waits for it to end.
- `setup` (optional): `true` when the adapter has [`setup`](#setup). Without it zk-auto never calls it.
- `folders` (optional): the full paths of the folders the sessions work in. On a Mac, `install` makes no service when macOS would not let it read one of them (see [Folders that macOS protects](#folders-that-macos-protects)). Leave it out when you cannot know them.

### `setup`

Optional: only `install` calls it, and only when `describe` says `"setup": true`. It gets no fields but `contract` and `profile`. Use it for a setting of the harness that zk-auto needs. It runs after the checks of `install` and before a service is written or started.

```json
{"changed": "Toy: the wait is off now (was 600)"}
```

- `changed` (optional): one line that says what you changed. `install` prints it. Answer `{}` when there was nothing to change.
- Every `install` calls it again, so a second call must change nothing.
- When it fails, `install` fails with your reason and starts nothing.

### `sessions`

The live sessions, archived ones left out. zk-auto asks for exact titles, `{"titles": ["zirkular/ZIR-1"]}`, or for all that match, `{"prefix": "", "key_re": "(?:[a-z0-9-]+/)?[A-Za-z0-9]+-\\d+"}`: the prefix as plain text, then the regular expression, over the whole title.

```json
{"sessions": [{"id": "abc", "title": "zirkular/ZIR-1", "started": 1766400000, "cwd": "/path", "background": false, "asking": false}]}
```

- `started`: seconds since 1970. When two sessions share a title, the newest wins.
- `cwd` (optional): where it runs.
- `background`: it has work running that will wake it later, or a turn that zk-auto did not start. It then takes a slot, and is not archived. Leave it out when the harness cannot tell: see [Nobody waits](#nobody-waits).
- `asking`: it waits on a person inside the harness. zk-auto starts no turn there until this is `false`, and sends nothing into one that it did not start. During a turn that zk-auto runs itself this is not read, so [`steer`](#steer) has to refuse a session that waits.

### `run`

One turn, from start to end. The adapter stays alive until the turn is over, and the turn is over when the adapter exits, also when something it started still runs.

```json
{"key": "ZIR-1", "title": "zirkular/ZIR-1", "session": null, "project": {"key": "ZIR", "name": "Zirkular"}, "prompt": "...", "model": "big", "provider": "acme", "reasoning": "high"}
```

- `session` is the id to go on with, or `null` for a new session, which must get the title `title`.
- `model`, `provider` and `reasoning` are optional and come only with a new session. If you cannot use one, say so on stderr and go on.
- zk-auto writes the prompt. An adapter may add lines about its own harness.

The answer is one JSON object per line. First the session, as soon as its id is known; `url` is optional and becomes the "Open" link:

```json
{"session": "abc", "url": "https://toy.example/abc"}
```

Last the outcome:

```json
{"outcome": "usage_limit", "resets_at": 1766403600, "reason": "weekly limit"}
```

- `ended`: the turn is over. The claim stays.
- `asking`: the session waits on a person inside the harness. The claim stays, and comments and mentions wait until `sessions` says it no longer asks. zk-auto posts one comment on the issue with the `reason` (optional), the link of the claim, and a mention of the issue's creator, else a workspace owner, if that is a person.
- `usage_limit`: the model provider refused. `resets_at` (optional) is in seconds since 1970. See [Usage limit](#usage-limit).
- `failed`: zk-auto releases the claim, says the `reason` and waits before the next try (see [Failed turns](#failed-turns)).

zk-auto ignores other records in between. The outcome counts, not the exit code.
No outcome on the last line, for example after a crash, is `failed`.
If the harness cannot run a project, answer `failed` with the reason.

### `steer`

Optional: zk-auto calls it only when `describe` says `"steers": true`. It gives a text to the turn that runs in a session: a turn that zk-auto runs itself, or one the harness opened (`background` is `true`). The text says who did what on the issue (a long line is cut, so it says to read the issue), to answer with `reply_to`, that a remark is not the answer to an open request, and that a paused issue means stop.

```json
{"session": {"id": "abc", "title": "zirkular/ZIR-1"}, "title": "zirkular/ZIR-1", "prompt": "..."}
{"delivered": true}
```

- `delivered`: `true` only when the text is in what the model reads. zk-auto then drops the events, and does not send them again.
- When the harness took the text but the model may not have read it yet, answer `{"delivered": false, "receipt": R}`, where `R` is any JSON value of yours. The events stay. At each pass zk-auto asks again, with `{"session", "title", "receipt": R}` and no `prompt`: answer `{"delivered": true}`, the same receipt while it can still arrive, or `{"delivered": false}` when it never will.
- `{"delivered": false}`: the turn did not get it. The events stay, and zk-auto tries again at the next pass, or wakes the session when the turn is over.
- Never start a turn, and never write into a session that waits on a person, which could take the text as the answer.
- A call that fails or takes more than 60 seconds does not fail the pass: zk-auto logs one line and keeps the events. A receipt it has stays.
- A turn that ends before the model read the text, and a harness that then drops it, must not count: the events go out again with the next wake. Twice is better than never.

During a [usage limit](#usage-limit) wait zk-auto does not call it.

### `archive`

Input: `{"session": {"id": "abc", "title": "zirkular/ZIR-1", "started": 1766400000, "cwd": "/path"}, "title": "zirkular/ZIR-1"}`.
Archive exactly that session, and answer `{"archived": true}`, or `false` if it was not possible now.
zk-auto calls it for the session of a Done issue, and for a session that a new one replaces after a [usage limit](#usage-limit).

### `where`

Input: `{"project": {"key": "ZIR", "name": "Zirkular"}}`. Answer `{"text": "..."}`: where a new session would run, in words, for `zk-auto status`.
It must change nothing. It is optional: exit 2, and `status` shows only the project's name.

### A template

This one is complete, and the tests run it. Copy it, and replace the JSON file with your harness:

```python
#!/usr/bin/env python3
"""A harness adapter for zk-auto. This toy keeps its sessions in a JSON file and runs no agent."""
import fcntl, json, re, sys, time
from pathlib import Path

STORE = Path.home() / ".toy-harness.json"


def load():
    return json.loads(STORE.read_text()) if STORE.exists() else []


def change(edit):
    """Save ``edit(sessions)``. Turns run at the same time: writers take turns on a lock, and the new file
    replaces the old one in one step, so a reader never sees half of it."""
    with open(STORE.with_suffix(".lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        new = STORE.with_suffix(".tmp")
        new.write_text(json.dumps(edit(load())))
        new.replace(STORE)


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
        new = {"id": sid, "title": call["title"], "started": time.time(), "background": False, "asking": False}
        change(lambda rows: rows + [new])
    print(json.dumps({"session": sid, "url": f"https://toy.example/{sid}"}), flush=True)
    return turn(call, sid)


def archive(call):
    change(lambda rows: [s for s in rows if s["id"] != call["session"]["id"]])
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

## The Hermes adapter

[`adapters/hermes`](adapters/hermes) is the default. The profile is a Hermes profile, and its `.env` holds the two variables.
- It runs `$ZK_AUTO_HERMES`, else `hermes` on `PATH`, else `~/.local/bin/hermes`.
- The "Open" link is `hermes://open/<session id>?profile=<profile>`.
- Hermes projects match Zirkular projects by name, ignoring case and punctuation. Two Zirkular projects with the same name share one.
- A project with a folder runs its sessions in the primary folder (`--in`).
- A session resumes in the folder it started in. If that folder is gone (moved, renamed or deleted), the adapter makes it again, empty, and the prompt of that turn says so: files the session remembers are elsewhere. If it cannot be made, the turn fails and names the folder.
- A missing project is created on its first issue, with its own empty folder `<profile home>/zk-projects/<slug>`, so the session shows under that project in the desktop app.
- A project someone made without a folder runs in the profile home and shows under Home; `harness.log` has one line about it.
- An archived Hermes project is not matched: a new one is created.
- Hermes titles are unique, archived sessions included, so a reopened issue's new session would find its title taken by the session archived at Done. The adapter then renames the archived session with that exact title, and every archived session whose title starts with `<title> #`, ASCII case ignored (a resume by title, `chat -c`, would pick the newest of those over the title itself, matched the same way), to `<title> (archived <last 8 characters of its id>)`, and titles the new session once more. Live sessions are never renamed: when a live one holds the title, the new session stays untitled, as before, and a live `<title> #…` still wins the resume. `harness.log` says what was renamed, or why not.
- Two runs never create the same project: they take turns on `<profile home>/cache/zk-auto/projects.lock`.
- `--model`, `provider` and `reasoning` become `hermes chat -m`, `--provider` and `--reasoning`.
- `background`: a live process that will notify the session, from Hermes' `processes.json`. Hermes sets that flag after it writes the file, so for a process with no flag there the adapter reads the tool result in the session's transcript (`state.db`, table `messages`), which says `notify_on_complete`. It also covers a running background subagent, and a turn that the gateway opened itself, for example when background work ended (tables `async_delegations` and `session_admissions`). All are private schemas. A session with a process that has only `watch_patterns` or a heartbeat is one it cannot tell.
- Every Python process that uses the profile rewrites `processes.json` from its own table, so a second one drops the gateway's jobs. The adapter therefore remembers the jobs it has seen, in the profile home, `cache/zk-auto/jobs.json`: a job counts while its process runs, also after the file loses it, and is classified as above. The memory holds the ids and the PID of a job, when its process started, and whether it notifies, watches or beats, never its command. Only a job whose entry shows that the process is its own is remembered, so one in a sandbox is not. A job is forgotten when its process ends, or when the PID belongs to another process (told apart by the start of the process: on Linux from `/proc`, on macOS from `ps`). `status`, which otherwise changes nothing, writes this cache too. While the memory cannot be read or written, the file alone counts. The limit: a job that another process drops before any call of zk-auto saw it is not remembered. zk-auto looks at every pass (`--interval`) and at the end of its turns.
- [`steer`](#steer) uses the gateway's `session.redirect`: a text that arrives while the model writes starts the request again with it, and one that arrives during a command moves the command to the background, without killing it. It runs [`adapters/_hermes_steer.py`](adapters/_hermes_steer.py) with Hermes' own Python (`hermes --run-module`), connects only to a gateway that already runs, and reads the session's transcript in `state.db` (table `messages`) before it says `delivered`, because `hermes chat` drops a text that the gateway took but the turn ended before reading. With no gateway, or an install whose `hermes` has no `--run-module`, nothing is sent and the events wait. With [the one-shot wait](#the-one-shot-wait) above 0, a turn that only waits for its own background command takes no text: Hermes answers `rejected`, and the events go in at a later pass or with the next wake.
- [`setup`](#setup) sets [the one-shot wait](#the-one-shot-wait) to 0.
- A turn that needs a person (an OK for a protected file) makes `hermes chat` exit 3 while the gateway keeps the turn. The adapter reads Hermes' `session_admissions` table (a private schema): a session is `asking` while it has a one-shot turn `queued` or `started`. Exit 3 with no such turn is `failed`, with Hermes' words on how to recover.
- A usage limit is a non-zero exit whose last stream-json `result` record says HTTP 429, "rate limit", "rate-limited", "usage limit" or "spend limit" in `text` or `error`.
- The reset time is `failure_resets_at` (an epoch) if the record has it, else the "(in 1h 01m)" of the sentence "Limit resets at HH:MM (in 1h 01m).", else the next HH:MM in local time. That sentence is Hermes's own wording, not a documented contract. If it changes, zk-auto falls back to the backoff below.

`--hermes PATH` is the old way to set `$ZK_AUTO_HERMES`. It still works in this release, hidden, and goes away in the next one.

### The one-shot wait

A zk-auto turn is a one-shot `hermes chat`. When the turn has a background command that will notify it, Hermes holds the turn open for `terminal.oneshot_completion_wait_seconds`, 600 by default. During that wait the turn takes no text, and zk-auto cannot start another one: a comment or a pause waits. So `install` sets the value to 0, and says the old one. The turn then ends at once, and the result of the command arrives as a new turn in the same session.

If your watcher was installed before zk-auto set this, run `install` again with the same options (`--router`, `--harness` and the limits), or set the value with the command below.

- The setting is for the whole profile. Every one-shot run of it, also a message from another bot or a script, now answers before its background job ends.
- If you start the watcher by hand and never ran `install`, set it yourself: `hermes -p NAME config set terminal.oneshot_completion_wait_seconds 0`.
- To undo it, set the old value that `install` said, or Hermes' default: `hermes -p NAME config set terminal.oneshot_completion_wait_seconds 600`. `uninstall` leaves the setting, and the next `install` sets 0 again.

## Usage limit

A model usage limit does not fail a turn.
The adapter says so with the outcome `usage_limit`. A `failed` turn follows [Failed turns](#failed-turns).

What zk-auto does next depends on the model of the session. A model is **routed** when `--router` or `--model` chose a model or a provider. A route with only `reasoning` does not choose a model.

### On a routed model: fall back to the default

- zk-auto runs the turn again at once, in a new session on the harness's default model, with no model, provider or reasoning. The profile is not held.
- The limit counts against the provider of the route, else against its model. While this fallback lasts, a start or a wake that would use it goes to the default model, without a try on the limited model. Other providers run as before.
- A session keeps its model, and a harness can refuse a new one on a resume. So zk-auto does not resume a session on the limited model: it archives it and starts a new one. The claim, the worktree and the comments stay.
- The new session has no memory. Its prompt says that it replaces a session that stopped on a usage limit, whether it holds the claim, and that it must read the issue and look for existing work first. Then comes the prompt of the turn that stopped. With a claim it also has the facts and rules of the start prompt.
- When `can_archive` is `false`, the newest session of a title wins. When it is `true` and `archive` answers `false` or fails, zk-auto starts no second session: the profile waits 15, 30, 60, then 120 min (not until the provider resets), and each new try archives again.
- zk-auto comments once on each issue for each wait: ``Usage limit of `acme` reached (resets 14:00). zk-auto goes on with the default model, in a new session.`` With no reset time, the part in brackets is left out.
- A fallback lasts until the reset time plus one minute, else 15, 30, 60, then 120 min. A new hit after it ended is the next step of that list. A turn on that model that starts after the last hit and ends well removes the entry.
- A turn that only answers a mention runs again, also on a finished issue. A work turn does not run again when its issue is Done, Canceled or in Backlog, or no longer holds this session's claim. A paused issue runs it after it is resumed.
- If the default model is at its limit too, the profile waits (below). While the profile waits, a turn on a routed model that hits its limit is saved and runs after the wait.
- The turn is saved (`retry.json`) before the old session is archived, until the new session has a name. If zk-auto stops in between, the next pass runs it.
- `fallback.json` in the state dir holds the fallbacks. `route.json` in the issue folder names the routed model of its session.
- The log has a line when a fallback starts, when it is extended, when the model works again, and for each issue that goes to the default. `zk-auto status` shows `fallback: acme is at its usage limit until HH:MM (attempt N, hit on SLUG/KEY)`, and `default model: ...` under each retry, waiting issue, wake or mention that would not get its model.

### On the default model: the profile waits

- The issue keeps its claim. zk-auto comments once: `Usage limit reached (resets HH:MM). zk-auto keeps the claim and runs this turn again then.` With no reset time known: `... and tries again in 15 min.` A retry that hits the limit again posts nothing.
- zk-auto adds one minute to a reset time it was given, so the first retry does not meet a provider whose reset lags. The comment shows the provider's time. With no reset time the wait is 15 min, then 30, 60, then 120 min each time.
- The whole profile waits. Until the wait ends zk-auto starts nothing, wakes nothing, answers no mention and sends nothing into a running turn, because those turns would hit the same limit. It still reads the feed (events pile up in each issue's `pending.json`), archives Done sessions and renews claims as above, that of a saved turn also in Todo, so a limit that lasts days never lets a claim lapse.
- The prompt of the turn is saved as `SLUG/KEY/retry-prompt.md`, with `SLUG/KEY/retry.json`. When the wait ends, the first pass runs that turn again before any wake or new start. It takes a slot like a wake (a person's reply to another issue takes one before it; one to its own issue waits with it), resumes the same session (or starts it, if the first turn never got one) and adds a digest of the events that came in meanwhile. If it hits the limit again, the wait is extended.
- A turn that only answers a mention (no claim) waits the same way, with no claim and no slot. Its mention is answered after the wait.
- A paused issue keeps its retry until it is resumed. An issue moved to Done, Canceled or Backlog, or one that no longer holds this session's claim, loses it, with one log line. The profile wait still lasts until its time.
- `limit.json` in the state dir holds the wait (`until`, `reason`, `attempt`, `key`, who was told). It survives a watcher restart. It goes away once the retried turns ended without a new limit.
- The log has one line when a wait starts, when it is extended and when it ends. `zk-auto status` shows `usage limit: waits until HH:MM (attempt N, hit on SLUG/KEY)` and the retries it would run, and changes nothing.

State is in `<home>/cache/zk-auto/`, where the adapter names the home: `feed.cursor`, `first-workspace`, `limit.json` during a usage limit, `fallback.json` for routed models that hit one, the lock files `pass.lock`, `runs.lock` and `failed.lock`, and in a folder `SLUG/KEY/` per issue `run.lock`, `prompt.md`, `route.json`, `pending.json`, `retry.json`, `retry-prompt.md`, `failed.json`, `stopped.json`, `answer-turn` (its latest turn acts on an answer without a claim), `zk-auto.log`, `harness.log` (what the adapter and the harness printed).
To try another board without touching the profile: `--url`, `--token-var NAME`, `--state-dir DIR`, `--title-prefix PREFIX`.
Other options: `--max-running`, `--max-per-project`, `--status` (repeatable), `--interval` (120 s), `--label`, `--model`, `--router`, `--harness`, `--harness-cmd`.
Exit codes: 0 ok, 1 local or usage error, 3 token rejected, 4 other API error. The token is never printed or logged.
Tests: `python3 tools/zk-auto/test_zk_auto.py` (a fake board, a fake `hermes`, a fake `systemctl` and `launchctl`; no network) and
`python3 tools/zk-auto/test_adapters.py` (a fake of each CLI, with recorded output). CI runs both on Linux and on a Mac.
