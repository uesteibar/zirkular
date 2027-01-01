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
- Done: Claude Code has no archive. The adapter forgets the session, and the conversation stays on disk.

## Codex

- A turn is `codex exec --json`, then `codex exec resume`. The title is set through `codex app-server`.
- `codex exec` cannot ask for an approval: what needs one is refused. It works in the sandbox of your
  Codex config, which can be read-only. For file edits: `"args": ["--sandbox", "workspace-write"]`.
- Least: the `zirkular` server with `default_tools_approval_mode = "approve"`. For single tools:
  `[mcp_servers.zirkular.tools.delete_issue]` with `approval_mode = "approve"`.
- Background work does not wake the session after its turn. The start prompt says so.
- A usage limit has its reset time when Codex prints one.
- Done: `codex archive`. A reopened issue gets a new session.

## OpenCode

- A turn is `opencode run`, on the OpenCode background server.
- Least: its default permissions. More: rules in `opencode.json`, or `"args": ["--auto"]`, which approves
  all that no rule denies.
- A model is `provider/model`, and the effort is its variant. An effort without a model is not used.
- Background commands wake the session.
- A usage limit has its reset time when the provider gives one.
- Done: the session is archived through the OpenCode API.

## Pi

- A turn is `pi -p --mode json`.
- Pi has no permission checks. It trusts a project folder only when you say so. Without
  `"args": ["--approve"]` it does not read `.pi/mcp.json` of a folder that you did not trust. The session
  then has no Zirkular tools, and the turn can end with no work done: the adapter cannot see that.
- A provider that comes from an extension needs the extension in `args`: `["-e", "/path/of/extension.ts"]`.
- Background work does not wake the session after its turn. The start prompt says so.
- A usage limit has its reset time when the provider gives one.
- Done: Pi has no archive. The adapter forgets the session, and the conversation stays on disk.

## T3 Code

By Marcio Barrios, in [#71](https://github.com/uesteibar/zirkular/pull/71).

- A turn is `t3 thread start --wait`, then `t3 thread send --wait`. T3 Code keeps the threads.
- `harness.json` also takes `"provider"`: the T3 provider of a model that comes with none. A model is used
  only together with a provider. Old installs: rename `t3.json` to `harness.json`.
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
It is the only one here with [`steer`](../README.md#steer): with the others, what arrives during a turn waits for it to end.
