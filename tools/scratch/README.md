# The scratch kit

A throwaway Zirkular on demo data, a browser and an Android app signed in to it, and a line between them that
can fail. `just scratch` prints the commands. Everything it makes is in `target/scratch/` and `target/pr/`.

It needs Node 22.18 or newer. Pictures need Chromium or Chrome (`ZK_CHROMIUM` names another one). The Android
commands need `adb` and `emulator` on the `PATH`, `ANDROID_HOME`, JDK 21 and a virtual device `zk_pixel`
(`ZK_AVD` names another one).

## Commands

```sh
just scratch up                                   # build what changed, start, print the URL and the people
just scratch shot ZIR-15 issue --before           # 1440 and 390 px, of this checkout and of origin/main
just scratch shot inbox answer --phone --as ane --click "Mentions" --wait "Seen"
just scratch android up                           # emulator, app, signed in
just scratch android link ZIR-15
just scratch android tap "In progress"
just scratch android shot status --dark
just scratch doctor                               # read only: current build, up, signed in; fails when not
just scratch down                                 # the servers and the emulator; the data stays
```

## Library

A script anywhere can import it by its path and run with `node my.ts`:

```ts
import { up, rest, tool, open, line, android, down } from "/path/to/checkout/tools/scratch/lib.ts";

const env = await up();                    // { fresh: true } starts over, { before: true } is origin/main
```

**REST and MCP**, as `unai` or `ane` (people), `tenex`, `forge` or `scout` (agents). A no throws `Refused`.

```ts
await rest(env, "unai", "PATCH", "/api/issues/ZIR-15", { due_date: "2030-01-31" });
const issue = await tool(env, "tenex", "get_issue", { key: "ZIR-15" });
const no = await rest(env, "ane", "GET", "/api/issues/ZIR-999").catch((e) => e.status); // 404
```

**A page.** `p.page` is the Playwright page, for all the rest; `p.bad` lists what went wrong on it.

```ts
const p = await open(env, { phone: true, dark: false, as: "ane" });
await p.go("ZIR-15");
await p.click("Due date");
await p.shot("due");                       // target/pr/due.png
console.log(p.bad, await p.overflow());
await p.close();
```

**A line**: a second address of the same server. Use `l.env` where you would use `env`.

```ts
const l = await line(env);
const p = await open(l.env);
l.cut();                                   // no connection
l.down();                                  // 502 for everything
l.slow(2000);                              // each request arrives 2 s late
l.hold(/^POST .*\/comments/);              // the server does it, its answer waits; no regex holds live events too
l.mend();                                  // all is well, and what was held arrives
await l.close();
```

**The phone.** `android.up(l.env)` signs it in through a line. Each method waits for what it needs.

```ts
const phone = await android.up(env);
await phone.link("ZIR-15");
await phone.tap("In progress");
await phone.text("in review");
console.log(await phone.ui(), await phone.crashes());
await phone.shot("status", { dark: true });
await phone.adb("shell", "date");          // anything else, on this emulator only
await android.down();
```

## Traps

- A label can be there twice. `click` takes the first; for another, use `p.page.getByRole(...)` or a longer label. `tap`
  takes the top one and says so; `tap "Approve" --nth 2` (`phone.tap("Approve", { nth: 2 })`) takes the second.
- The demo data has no due dates and one workspace. Add what you need with `rest`.
- `--before` copies the data of `up` each time, so change the data first. When the branch adds a migration, `origin/main`
  gets demo data of its own. It is the `origin/main` you fetched last.
- The web app has no dark theme: `--dark` only asks for it.
- A virtual device that already holds the app signed with another key gets it uninstalled first, in our emulator only.
- Reading the phone's screen takes about 2 s, so a toast of 5 s is hard to tap. The keyboard moves what is under it.
- `down` cannot find a server whose `target/scratch/` you deleted: run `down` first. One command at a time per checkout.
