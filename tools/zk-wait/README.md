# zk-wait

No-LLM notifier for an agent session: it polls Zirkular's member feed and exits 0 with a short digest when an issue needs attention.
By default it wakes only for events on issues whose live claim has session `X` (`--session X`), plus `issue.released` of such an issue. Optional `--issue KEY` (repeatable) narrows it further: only those issues, and still only when claimed by `X`. There is no flag to turn the filter off.
Run it with `ZIRKULAR_URL=https://zirkular.example ZIRKULAR_TOKEN=zkt_... tools/zk-wait/zk-wait --session "$SESSION"`; `--token-env NAME` reads the token from another env var.
Use `--url` instead of `$ZIRKULAR_URL`, `--interval 20`, `--timeout 21600` (6 h), and `--cursor-file PATH` (default `~/.cache/zk-wait/<session>.cursor`, mode 600, parent directory 700; the sidecar `<cursor-file>.claims` holds the known claimed issues, mode 600). A `/` in the session is written `%2F` in the default file name.
Hermes: `terminal(command="... zk-wait --session $SESSION", background=true, notify=true)` wakes the chat with the exit notice.
Pi: run it as a background shell task and read stdout when the task exits.
Claude Code: run it with `Bash` and `run_in_background: true`; the completion notification wakes you.
After acting on the digest, run zk-wait again; it starts after the cursor and does not replay old events.
Exit codes: 0 woke with a digest (act, then run again), 2 timeout, 3 token rejected, 4 other 4xx (message on stderr), 1 local config/usage error.
Network errors and 5xx retry with backoff capped at 60 s; the token is never printed or logged.
The digest prints at most 20 event lines, oldest first, then `next: act, then run zk-wait again`; `project.deleted` has no event key in the feed, so deleting a whole project does not wake it.
Saving a title or description never wakes it: a human typing saves many times. A minute after the last save the server writes one `issue.text_settled` event. If the issue is claimed by your session (the gate above), and someone else made the edit, that wakes you once, with a line like `ZIR-9 · Unai edited the description`. Your own edits never wake you, and neither does an edit that only mentions you (that is in `get_feed` only). A comment, an answer or a status change on a gated issue wakes it too. An unclaimed issue assigned to the agent does not wake a session.

## Several workspaces

One zk-wait per token covers every workspace the agent is in: there is no workspace option. Two workspaces may both have a `ZIR-1`, and a claim in one never wakes for the other. When the agent is in two or more, each line says which (`ZIR-1 in workspace home · Unai commented: ...`): pass that as `workspace` to the issue tools. `--issue ZIR-1` means that key in any workspace, `--issue home/ZIR-1` in that one.
