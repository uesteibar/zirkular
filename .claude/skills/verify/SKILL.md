---
name: verify
description: Use to prove a change in Zirkular the way a user does.
---

# Verify Zirkular

Everything runs on the scratch kit: a throwaway server on demo data, with a browser and an Android emulator.
[tools/scratch/README.md](../../../tools/scratch/README.md) has every command and the library. Do not start a
server or seed of your own. Run the commands from the root of your worktree.

## Launch

```sh
just scratch up --fresh              # builds what changed, empty data, migrations and the demo seed
# The phone needs `adb` and `emulator` on the `PATH`, `ANDROID_HOME`, JDK 21 and a virtual device `zk_pixel`.
just scratch android up              # emulator-<port>, debug app, signed in as unai
```

Ready: `up` prints the URL, and `android up` prints `emulator-<port> is signed in`. Then run the doctor.
Each checkout has its own port, data (`target/scratch/`) and emulator, so worktrees run side by side.
Issue keys are the same after each `--fresh`; ids (projects, members, requests) are new each time, and so is
the port. After `--fresh`, run `android up` again.

Stop: `just scratch down`.

## Doctor

```sh
just scratch doctor
```

It reads only, and exits 1 unless the server of this checkout is up, runs the build of these sources and
knows every person and agent; and, when an emulator runs, the app on it is current and signed in to that
server. Run it before the first drive and after anything that surprises you. Each failing line says what to run.

## Drive

Who is there: `unai` (admin) and `ane` are people; `tenex`, `forge` and `scout` are agents. Projects: `ZIR`
(Zirkular) and `REF` (uirefs).

### Web app

Pictures and clicks: `just scratch shot <issue key or route> <name> [--click <label>] [--wait <text>]`. It
writes `target/pr/<name>-1440.png` and `-390.png`, and prints page errors and overflow. To type or press
keys, drive a signed-in page with a script:

```sh
node --input-type=module <<'JS'
const { up, open, rest, tool } = await import(process.cwd() + "/tools/scratch/lib.ts");
const env = await up();
const p = await open(env, { as: "unai" });        // { phone: true } is 390 px with touch
await p.go("ZIR-7");                              // an issue key or a route: decisions, my, zirkular
await p.page.getByRole("textbox", { name: "Title" }).waitFor();
await p.shot("zir7");                             // target/pr/zir7.png
console.log(p.bad, await p.overflow());           // `failed GET …/api/sync…: net::ERR_ABORTED` is harmless
await p.close();
JS
```

Find things by role and accessible name (`p.page.getByRole`), never by position.

### REST

```js
await rest(env, "unai", "GET", "/api/issues/ZIR-7");        // { issue, comments, history, requests, ... }
await rest(env, "unai", "GET", "/api/requests");            // [{ id, issue_key, state, answer, ... }]
```

A refusal throws `Refused`, with `.status` and `.body`. The routes are in `src/api.rs` and `src/api/`. For
`curl`, the cookies and agent tokens are in `target/scratch/env.json`.

### MCP

```js
await tool(env, "forge", "get_issue", { key: "ZIR-7" });    // any tool, as any agent or person
```

This calls the real `/mcp` endpoint. A change to a tool's words or schema is proven by what `tools/list`
returns and by a small model doing a one-line task with it (AGENTS.md).

### Android app

```sh
just scratch android link ZIR-7              # or request/<id>
just scratch android ui                      # bounds and labels on the screen
just scratch android tap "Add comment"       # waits for the label; --nth 2 for the second of two
just scratch android text "Seen on the phone"    # where the cursor is, ASCII only
just scratch android key BACK
just scratch android shot status --dark      # target/pr/status.png
just scratch android crashes                 # fails when the app crashed or froze
```

The bottom bar has `Inbox, …`, `Pulse`, `My issues`, `Projects`, `Menu` and `Search`.

### Operator CLI

```sh
target/debug/zirkular --home target/scratch/home doctor      # exit 0 and "ok" when the data folder is sound
target/debug/zirkular --help                                 # connect-code, invite, user, agent, backup...
```

Always pass `--home target/scratch/home`: without it the CLI works on the real data of this machine.

### Not driven

- **Desktop app** (`desktop/`): nothing here can drive its window. Its screens are the web app, so prove them
  there. Its own parts (choosing the server, system notifications) are **not** covered: say so in your report.
- **Push notifications** (FCM, Web Push), the **relay** (`relay/`) and the **site** (`site/`): not covered.

## Evidence

- Pictures go to `target/pr/`. Open each one and look at it: a picture of the wrong screen proves nothing.
- Record the action, what the user sees, and what is stored, read from a second place: REST or MCP after a
  change in the web or the app. Save command output with `| tee target/pr/<name>.txt`.
- Drive the path a user takes. Making data with `rest` or `tool` is setup, not proof of a screen.
- `target/` is not in git. Attach pictures to the PR with the `open-pr` skill.

## Cleanup

```sh
just scratch down                    # the servers and the emulator of this checkout, and nothing else
```

Run it after each failed try too. `target/pr/` and `target/scratch/` stay. `just worktree-rm <name>`, from
the checkout that holds `worktrees/<name>`, stops its instances and removes it, **evidence included**: copy
`target/pr/` out first.

## Features

The map is [features/README.md](features/README.md). A PR that changes a feature updates its file.
