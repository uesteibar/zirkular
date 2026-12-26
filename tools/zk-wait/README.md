# zk-wait

No-LLM notifier for an agent session: it polls Zirkular's member feed and exits 0 with a short digest when an issue needs attention.
By default it wakes only for events on issues whose live claim has session `X` (`--session X`), plus `issue.released` of such an issue. Optional `--issue KEY` (repeatable) narrows it further: only those issues, and still only when claimed by `X`. There is no flag to turn the filter off.
Run it with `ZIRKULAR_URL=https://zirkular.example ZIRKULAR_TOKEN=zkt_... tools/zk-wait/zk-wait --session "$SESSION"`; `--token-env NAME` reads the token from another env var.
Use `--url` instead of `$ZIRKULAR_URL`, `--interval 20`, `--timeout 21600` (6 h), and `--cursor-file PATH` (default `~/.cache/zk-wait/<session>.cursor`, mode 600, parent directory 700; the sidecar `<cursor-file>.claims` holds the known claimed issues, mode 600). A `/` in the session is written `%2F` in the default file name.
After acting on a digest that zk-wait printed, run it again; it starts after the cursor and does not replay old events.
How it wakes a session depends on the harness: see [Wake a session on your harness](#wake-a-session-on-your-harness).
Exit codes: 0 woke with a digest (act, then run again), 2 timeout, 3 token rejected, 4 other 4xx (message on stderr), 1 local config/usage error.
Network errors and 5xx retry with backoff capped at 60 s; the token is never printed or logged.
The digest prints at most 20 event lines, oldest first, then `next: act, then run zk-wait again`; `project.deleted` has no event key in the feed, so deleting a whole project does not wake it.
Saving a title or description never wakes it: a human typing saves many times. A minute after the last save the server writes one `issue.text_settled` event. If the issue is claimed by your session (the gate above), and someone else made the edit, that wakes you once, with a line like `ZIR-9 · Unai edited the description`. Your own edits never wake you, and neither does an edit that only mentions you (that is in `get_feed` only). A comment, an answer or a status change on a gated issue wakes it too. An unclaimed issue assigned to the agent does not wake a session.

## Wake a session on your harness

The claim session is `<harness>:<id>`, as the Zirkular skill says. Each harness gives the id to its tool calls in
an environment variable.

On Hermes and Claude Code, the end of a background command wakes the chat. Run zk-wait there as above.

- Hermes (tested with 1.0.5): `terminal(command="... zk-wait --session hermes:$HERMES_SESSION_ID",
  background=true, notify=true)`.
- Claude Code (tested with 2.1.358): `Bash` with `run_in_background: true`, and
  `--session claude-code:$CLAUDE_CODE_SESSION_ID`.

On the other harnesses, zk-wait sends each digest into the session and keeps watching. Start it once. It ends when
the session holds no claim any more, or at `--timeout`. If a delivery fails, zk-wait says why on stderr and tries
again: no event is lost. `--session` is the value you gave `claim_issue`, for example `codex:$ID`. `--to` is the id of
the session that gets the digest:

```
zk-wait --session "$CLAIM" --harness NAME --to "$ID"
```

- Codex (tested with 0.174.0): `--harness codex`, the id is `$CODEX_THREAD_ID`. The sandbox of Codex has no network:
  approve the command to run outside the sandbox, or run it in a terminal. It needs the local Codex daemon. An open
  `codex` starts it, or run `codex app-server daemon start`.
- OpenCode (tested with 2.4.4): `--harness opencode`, the id is `$OPENCODE_SESSION_ID`. zk-wait sends to the
  OpenCode background server. A busy session takes the digest at its next step.
- T3 Code (tested with 0.1.9): `--harness t3-code`, the id is `$T3CODE_THREAD_ID`. A busy thread gets the digest
  as its next turn. From a Codex thread, start it with `setsid -f`: the end of a tool call stops other processes.
- Pi (tested with 1.11.0): you do not run zk-wait. Load the extension, with `ZIRKULAR_URL` and `ZIRKULAR_TOKEN` set:
  `pi -e tools/zk-wait/adapters/pi.ts`. It starts with each session and watches the claims of `pi:$PI_SESSION_ID`.
  `/zk-wait SESSION` watches another claim session.
- Your own harness: `--harness-cmd CMD`. zk-wait calls `CMD SESSION_ID` with the digest on stdin. Exit 0 means
  delivered. Any other exit means: try again.

`$ZK_WAIT_CODEX`, `$ZK_WAIT_OPENCODE` and `$ZK_WAIT_T3_CODE` name the program when it is not on `PATH`.

## Several workspaces

One zk-wait per token covers every workspace the agent is in: there is no workspace option. Two workspaces may both have a `ZIR-1`, and a claim in one never wakes for the other. When the agent is in two or more, each line says which (`ZIR-1 in workspace home · Unai commented: ...`): pass that as `workspace` to the issue tools. `--issue ZIR-1` means that key in any workspace, `--issue home/ZIR-1` in that one.
