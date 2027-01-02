# Feature map

## Baseline

Every recipe starts from `just scratch up --fresh` (and `just scratch android up` for the phone), then
`just scratch doctor` exits 0. A script starts like this; the recipes leave these lines out:

```js
const { up, open, rest, tool } = await import(process.cwd() + "/tools/scratch/lib.ts");
const env = await up();
const p = await open(env, { as: "unai" });       // and `await p.close()` at the end
```

## Conventions

- Run it with `node --input-type=module <<'JS' … JS` from the root of the worktree.
- `p` is the web app as `unai`. `tool(env, <agent>, …)` is MCP. `z` stands for `just scratch android`.
- A recipe changes the data. Start over with `--fresh` before you trust a count or an order.

## Proof rules

- Screen proof includes a picture in `target/pr/` that you looked at.
- CLI proof includes the command, its output and the exit code.
- A change to stored data is proven from a second place that only reads: `rest` or `tool`.
- A feature is proven on each surface the change touches: web, Android, REST and MCP.

## Features

- [decisions.md](decisions.md): an agent asks, a human answers.
- [issues.md](issues.md): the board of a project, a new issue, status and assignee.
- [issue-page.md](issue-page.md): read an issue, comment, rename it.
- [agent-loop.md](agent-loop.md): how an agent finds, claims, moves and reports its work over MCP.

Not mapped yet: Mentions, My issues, Pulse, search, projects and epics, labels, saved views, recurring issues,
attachments, connecting agents, members and workspaces, settings.
