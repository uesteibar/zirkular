# The bundled adapters

`zk-auto install --profile NAME --harness NAME` picks one. The short setup of each is in
[the zk-auto README](../README.md#set-it-up-on-your-harness). This page says the rest.
For another harness, [write your own](../README.md#something-else-write-an-adapter).

Each one is tested in CI against a fake of its CLI that prints recorded output. A newer version of a
harness can change that output.

## What Claude Code, Codex, OpenCode, Pi and T3 Code share

`harness.json` is in `~/.config/zk-auto/NAME/`:

```json
{"projects": {"ACME": "/full/path/of/the/folder"}, "args": [], "parallel": false}
```

- `projects`: the folder of each Zirkular project. zk-auto leaves every other project alone.
- `args`: arguments for the harness CLI, on every turn.
- `parallel`: `true` lets `--max-running` sessions work at the same time, also in one folder.
- A new session gets the model, provider and effort that `--model` or a router gave. The adapter says in
  `harness.log` what the harness cannot use. A resumed session keeps its model.
- A session resumes in the folder it started in.
- A resume of a session that no longer exists fails with that reason. The next start makes a new session.
- The CLI is taken from `$ZK_AUTO_<NAME>` (`ZK_AUTO_CLAUDE_CODE`, `ZK_AUTO_CODEX`, `ZK_AUTO_OPENCODE`,
  `ZK_AUTO_PI`, `ZK_AUTO_T3_CODE`), else from `PATH`, else from its usual install folder. A service has a
  shorter `PATH` than your shell.
- All that the CLI prints goes to `harness.log` of the issue.

Claude Code, Codex, OpenCode and Pi have no list of sessions that zk-auto can read. Their adapters keep
one in `sessions-<harness>.json`, next to `harness.json`.

### Events during a turn

Claude Code, Codex, OpenCode and Pi have [`steer`](../README.md#steer): what happens on the issue while a turn
runs goes into that turn. [T3 Code](#t3-code) does not.

- zk-auto sends into the turns that it runs. It does not see a turn that you opened in the session yourself.
- The events stay until the model got them. A turn that ends first leaves them for the next one.

Claude Code, Codex and Pi do it alike. `steer` writes the text into `steer/` of the profile, and a hook that
the adapter adds to its own turns gives it to the model. Your settings and your own hooks stay as they are.

- The text goes in after a tool call. A turn that calls no more tools, because it writes its last answer or
  only waits for background work, takes nothing.
- The tool calls of a subagent do not take it.
- One delivery is at most 8000 bytes. A longer text waits for the end of the turn.

### Permissions

An adapter never turns a permission check off. You decide what a session can do, with the settings of
the harness or with `args`. Every refused tool is one line in `harness.log`.
If the harness refuses a Zirkular tool, and the session could not comment, ask, or change the issue in that turn,
the turn fails and the comment on the issue says what to change.

The adapters see a Zirkular tool by the server name `zirkular`: keep that name.

## Claude Code

- A turn is `claude -p`, with the title as `--name`.
- `claude -p` does not ask whether you trust the folder, and it loads the `.mcp.json` there. Give it only
  folders that you trust.
- Least: `"--allowedTools=mcp__zirkular"`. Changing files in the project folder: `"--allowedTools=mcp__zirkular,Edit(./**)"`. More: add tools to it, as in
  `"--allowedTools=mcp__zirkular,Bash(git:*)"`.
- Background commands, subagents and monitors wake the session. Claude Code stops a background command
  of an unattended run after 10 minutes. The adapter raises that to 2 hours, the documented maximum. It sets
  `BASH_DEFAULT_TIMEOUT_MS`, `BASH_MAX_TIMEOUT_MS` and `CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS` when the
  environment does not set them. The default limit of a foreground command rises with it.
- A usage limit has its reset time, and zk-auto waits for it.
- [During a turn](#events-during-a-turn): a `PostToolBatch` hook, from a plugin given with `--plugin-dir`. The
  model sees the text as feedback of a hook, not as a message from you. With `--bare` in `args` no hook runs,
  and the events wait.
- Done: Claude Code has no archive. The adapter forgets the session, and the conversation stays on disk.

## Codex

- A turn is `codex exec --json`, then `codex exec resume`. The title is set through `codex app-server`.
- `codex exec` cannot ask for an approval: what needs one is refused. It works in the sandbox of your
  Codex config, which can be read-only. For file edits: `"args": ["--sandbox", "workspace-write"]`.
- Least: the `zirkular` server with `default_tools_approval_mode = "approve"`. For single tools:
  `[mcp_servers.zirkular.tools.delete_issue]` with `approval_mode = "approve"`.
- Background work does not wake the session after its turn. The start prompt says so.
- A usage limit has its reset time when Codex prints one.
- [During a turn](#events-during-a-turn): a `PostToolUse` hook given with `-c`, trusted for that run with the
  hash that `codex app-server` lists for it. That is one more call before each turn. zk-auto learns that the
  model got the text only when the turn ends. A Codex that does not list the hook gets nothing, and the
  events wait.
- Done: `codex archive`. A reopened issue gets a new session.

## OpenCode

- A turn is `opencode run`, on the OpenCode background server.
- Least: its default permissions. More: rules in `opencode.json`, or `"args": ["--auto"]`, which approves
  all that no rule denies.
- A model is `provider/model`, and the effort is its variant. An effort without a model is not used.
- Background commands wake the session.
- A usage limit has its reset time when the provider gives one.
- [During a turn](#events-during-a-turn): `steer` puts the text into the session's inbox over the API of the
  background service, which hands it to the model at its next step. One that comes during the last answer
  adds a step to the turn. Without a running service (`opencode service start`), or with `--standalone` in
  `args`, nothing is sent and the events wait. A new session takes nothing before its first response.
- Done: the session is archived through the OpenCode API.

## Pi

- A turn is `pi -p --mode json`.
- Pi has no permission checks. It trusts a project folder only when you say so. Without
  `"args": ["--approve"]` it does not read `.pi/mcp.json` of a folder that you did not trust. The session
  then has no Zirkular tools, and the turn can end with no work done: the adapter cannot see that.
- A provider that comes from an extension needs the extension in `args`: `["-e", "/path/of/extension.ts"]`.
- Background work does not wake the session after its turn. The start prompt says so.
- A usage limit has its reset time when the provider gives one.
- [During a turn](#events-during-a-turn): an extension given with `-e` sends the text as a steering message
  after a tool call.
- Done: Pi has no archive. The adapter forgets the session, and the conversation stays on disk.

## T3 Code

By Marcio Barrios, in [#71](https://github.com/uesteibar/zirkular/pull/71).

- A turn is `t3 thread start --wait`, then `t3 thread send --wait`. T3 Code keeps the threads.
- `harness.json` also takes `"provider"`: the T3 provider of a model that comes with none. A model is used
  only together with a provider. Old installs: rename `t3.json` to `harness.json`.
- No [`steer`](../README.md#steer): the `t3` CLI only queues a message for a busy thread, and the `steer` mode
  of the T3 server needs an MCP client that a person approves. What arrives during a turn waits for its end.
- T3 Code runs threads with full access by default. The adapter changes no permission.
- While a thread waits for your answer inside T3 Code, zk-auto holds comments and mentions back.
- A usage limit has its reset time when the provider gives one.
- Done: with a `t3` that has `thread settle` (0.1.18), the thread is settled. An older one cannot: the start
  prompt asks the agent to settle its own thread.
- The thread id comes from the line `Thread <id>` that `t3 thread start` prints. It is not documented, so a
  new T3 Code version can break it.

## Hermes

The default. See [the zk-auto README](../README.md#the-hermes-adapter). It needs no `harness.json`.
`install` changes one setting of the profile: [the one-shot wait](../README.md#the-one-shot-wait).
It has [`steer`](../README.md#steer) too: [how](../README.md#the-hermes-adapter).
