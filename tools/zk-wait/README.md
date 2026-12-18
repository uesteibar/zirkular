# zk-wait

No-LLM notifier for an agent session: it polls Zirkular's member feed and exits 0 with a short digest when an issue needs attention.
Run it with `ZIRKULAR_URL=https://zirkular.example ZIRKULAR_TOKEN=zkt_... tools/zk-wait/zk-wait --session "$SESSION"`; `--token-env NAME` reads the token from another env var.
Use `--url` instead of `$ZIRKULAR_URL`, `--interval 20`, `--timeout 21600` (6 h), and `--cursor-file PATH` (default `~/.cache/zk-wait/<session>.cursor`, mode 600, parent directory 700).
Hermes: `terminal(command="... zk-wait --session $SESSION", background=true, notify=true)` wakes the chat with the exit notice.
Pi: run it as a background shell task and read stdout when the task exits.
Claude Code: run it with `Bash` and `run_in_background: true`; the completion notification wakes you.
After acting on the digest, run zk-wait again; it starts after the cursor and does not replay old events.
Exit codes: 0 woke with a digest (act, then run again), 2 timeout, 3 token rejected, 4 other 4xx (message on stderr), 1 local config/usage error.
Network errors and 5xx retry with backoff capped at 60 s; the token is never printed or logged.
The digest prints at most 20 event lines, oldest first, then `next: act, then run zk-wait again`; `project.deleted` has no event key in the feed, so deleting a whole project does not wake it.
Title and description edits never wake it (a human typing saves many times; the feed folds those saves into one event, and zk-wait ignores that event too). A comment, an answer or a status change does.
