// What the scripts of others rely on. No browser and no emulator: node --test tools/scratch/scratch.test.ts
import assert from "node:assert/strict";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { doctor, down, line, parseUi, find, rest, SCRATCH, tool, up, type Env, type Line } from "./lib.ts";

const DIR = join(SCRATCH, "test");
let env: Env;
let l: Line;

before(async () => {
  env = await up({ dir: DIR, fresh: true });
  l = await line(env);
});
after(async () => {
  await l?.close();
  await down(DIR);
});

/** The live stream through the line, read until `text` comes by. */
async function stream(signal: AbortSignal) {
  const answer = await fetch(`${l.env.base}/api/sync`, { headers: { Cookie: env.people.ane!.cookie }, signal });
  const reader = answer.body!.pipeThrough(new TextDecoderStream()).getReader();
  let seen = "";
  return {
    get seen() { return seen; },
    async until(text: string) {
      while (!seen.includes(text)) {
        const { done, value } = await reader.read();
        if (done) throw new Error(`the stream ended before "${text}"`);
        seen += value;
      }
    },
  };
}
const TIMEOUT = 5_000;
const comment = (body: string) => rest(env, "unai", "POST", "/api/issues/ZIR-1/comments", { body });

test("a person uses REST and an agent uses MCP on the same data", async () => {
  await rest(env, "ane", "POST", "/api/issues/ZIR-1/comments", { body: "Seen from the phone" });
  const issue = await tool(env, "forge", "get_issue", { key: "ZIR-1" });
  assert.match(JSON.stringify(issue), /Seen from the phone/);
});

test("up again reuses the live server, and starts it on the same port and data after it was killed", async () => {
  assert.equal((await up({ dir: DIR })).pid, env.pid);
  await comment("Written before the crash");
  process.kill(env.pid, "SIGKILL");
  const again = await up({ dir: DIR });
  assert.equal(again.base, env.base);
  assert.match(JSON.stringify(await rest(again, "ane", "GET", "/api/issues/ZIR-1")), /Written before the crash/);
});

const failed = async () => (await doctor(DIR)).filter((c) => c.state === "fail").map((c) => c.name);

test("doctor passes on the instance that up started", async () => {
  await up({ dir: DIR });
  assert.deepEqual(await failed(), []);
});

test("doctor reports a stopped server, and does not start it", async () => {
  const before = await up({ dir: DIR });
  await down(DIR);
  assert.deepEqual(await failed(), ["server"]);
  await assert.rejects(fetch(`${before.base}/api/health`));
  env = await up({ dir: DIR });
});

/** Runs `check` while the record of the instance is changed by `edit`. */
async function withRecord(edit: (record: Env) => void, check: () => Promise<void>) {
  const file = join(DIR, "env.json");
  const kept = readFileSync(file, "utf8");
  const record = JSON.parse(kept);
  edit(record);
  writeFileSync(file, JSON.stringify(record));
  try {
    await check();
  } finally {
    writeFileSync(file, kept);
  }
}

test("doctor fails when a newer build than the running one is there", async () => {
  await withRecord((r) => void (r.built -= 1000), async () => assert.deepEqual(await failed(), ["build"]));
});

test("doctor fails when someone is not signed in", async () => {
  await withRecord((r) => void (r.people.ane!.cookie = "zk_session=gone"), async () => assert.deepEqual(await failed(), ["sign-in"]));
});

test("the line passes the live stream, and cuts it", async () => {
  const live = await stream(AbortSignal.timeout(TIMEOUT));
  await comment("Over the line");
  await live.until("Over the line");
  l.cut();
  await assert.rejects(live.until("never"));
  await assert.rejects(rest(l.env, "ane", "GET", "/api/me"), TypeError);
  l.mend();
  await rest(l.env, "ane", "GET", "/api/me");
});

test("the line answers 502 until it is mended", async () => {
  l.down();
  await assert.rejects(rest(l.env, "ane", "GET", "/api/me"), { status: 502 });
  l.mend();
  await rest(l.env, "ane", "GET", "/api/me");
});

test("the line holds the answer to a write the server did, and hands it over when mended", async () => {
  l.hold(/^POST /);
  let answered = false;
  const write = rest(l.env, "ane", "POST", "/api/issues/ZIR-2/comments", { body: "Held on its way back" }).then(() => (answered = true));
  const done = async () => /Held on its way back/.test(JSON.stringify(await rest(l.env, "ane", "GET", "/api/issues/ZIR-2")));
  while (!(await done())) await new Promise((r) => setTimeout(r, 20));
  assert.equal(answered, false);
  l.mend();
  await write;
});

test("the parser finds a label of the Android app: the whole one first, then a part in any case, and descriptions too", () => {
  const nodes = parseUi(readFileSync(join(import.meta.dirname, "ui-dump.xml"), "utf8"));
  assert.deepEqual(find(nodes, "Inbox")?.box, [53, 174, 220, 257]);
  assert.equal(find(nodes, "change-log schema")?.text, "Approve the change-log schema");
  assert.deepEqual(find(nodes, "unread mentions")?.box, [57, 2171, 214, 2292]);
  assert.equal(find(nodes, "Not there"), undefined);
});

test("the parser takes the nth of a label that is on the screen more than once", () => {
  const node = (text: string, bounds: string) => `<node text="${text}" class="android.widget.TextView" bounds="${bounds}" />`;
  const nodes = parseUi(`<?xml version="1.0"?><hierarchy>${node("Approve", "[350,1131][478,1179]")}${node("Approve the change-log schema", "[169,1184][775,1237]")}${node("Approve", "[60,2000][1020,2120]")}</hierarchy>`);
  assert.deepEqual(find(nodes, "Approve")?.box, [350, 1131, 478, 1179]);
  assert.deepEqual(find(nodes, "Approve", 2)?.box, [60, 2000, 1020, 2120]);
  assert.equal(find(nodes, "Approve", 3), undefined);
  assert.equal(find(nodes, "change-log", 2), undefined);
});
