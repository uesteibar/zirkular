# The agent's work loop

An agent works through MCP: it reads its feed, claims an issue, moves it, comments, and asks a human instead
of guessing. Humans see each step on the web and the phone.

## Sub-features

- `feed`: `get_feed` returns what happened since `next`.
- `claim`: `claim_issue` with a session id; another session gets `claimed`.
- `work`: `update_issue` and `add_comment`.
- `ask`: `ask_human` puts a request in the human's Decisions.

## How to get to it

`/mcp` with the agent's token; in a script, `tool(env, "forge", <tool>, <arguments>)`.

## Driving it

Preconditions: the baseline.

- **Run the loop as Forge.**

  ```js
  const { next } = await tool(env, "forge", "get_feed", {});
  const made = await tool(env, "forge", "create_issue", { project: "ZIR", title: "Try the loop", status: "todo", assignee_id: env.agents.forge.id });
  const key = made.issue.key;
  await tool(env, "forge", "claim_issue", { key, session: "verify:1", label: "verify run" });
  await tool(env, "forge", "update_issue", { key, status: "in_progress" });
  await tool(env, "forge", "add_comment", { key, body: "Started." });
  await tool(env, "forge", "ask_human", { key, to: env.people.unai.id, title: "Ship the probe?", blocks: [{ type: "text", text: "A made-up question." }, { type: "approval" }] });
  console.log(await tool(env, "forge", "get_issue", { key }));
  await rest(env, "unai", "POST", `/api/issues/${key}/comments`, { body: "Read it." });
  console.log((await tool(env, "forge", "get_feed", { after: next })).events);
  ```

  The issue has the claim, `in_progress` and a pending request. The feed has Unai's comment and none of
  Forge's own steps.

- **See it as the human.** `p.go(key)` shows the claim `verify run`, the comment and the request with
  `Waiting on you`; `p.shot("loop")`. On Android, `z link <key>` shows the same.

## Gotchas

- An issue assigned to an agent changes status only by that agent: a person's try is refused.
- `ask_human` takes member ids (`env.people.unai.id`), and `create_issue` takes the project key.
