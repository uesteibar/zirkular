// The scratch server: this checkout's debug binary on demo data, or origin/main's on a copy of that data.
import { execFile, spawn, spawnSync } from "node:child_process";
import {
  cpSync, existsSync, mkdirSync, mkdtempSync, openSync, readdirSync, readFileSync, rmSync, statSync,
  writeFileSync,
} from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { promisify } from "node:util";

export const ROOT = resolve(import.meta.dirname, "../..");
export const SCRATCH = join(ROOT, "target/scratch");
/** The checkout of origin/main that `--before` runs. */
const MAIN = join(SCRATCH, "main");
/** For the browser and the phone alike, whatever the zone of this machine. */
export const TIMEZONE = "Europe/Madrid";
const HOST = "127.0.0.1";
/** Where real Zirkular servers listen. */
const LIVE_PORTS = [7780, 7790, 7791];
const START_MS = 20_000;
const STOP_MS = 3_000;

export interface Person { id: string; name: string; email: string; cookie: string }
export interface Agent { id: string; name: string; token: string }
export interface Env {
  base: string;
  /** The slug of the demo workspace. */
  slug: string;
  /** By first name, in lower case. */
  people: Record<string, Person>;
  agents: Record<string, Agent>;
  /** Issues to open: key to title. */
  issues: Record<string, string>;
  home: string;
  pid: number;
  /** When the binary that runs was built: a newer one takes its place on the next `up`. */
  built: number;
}

/** An answer that says no: an HTTP status of 400 or more, or an MCP tool error (status 0). */
export class Refused extends Error {
  status: number;
  body: any;
  constructor(what: string, status: number, body: any) {
    super(`${what}: ${status || "tool error"} ${JSON.stringify(body)}`);
    this.name = "Refused";
    this.status = status;
    this.body = body;
  }
}

export const say = (line: string) => console.error(line);

export function run(command: string, args: string[], cwd = ROOT) {
  const r = spawnSync(command, args, { cwd, encoding: "utf8", maxBuffer: 1e8 });
  if (r.status !== 0) throw new Error(`${command} ${args.join(" ")}: ${r.error?.message ?? r.stderr + r.stdout}`);
  return r.stdout;
}

/** For what takes long: other work goes on meanwhile. */
export const runLong = (command: string, args: string[], cwd = ROOT) =>
  promisify(execFile)(command, args, { cwd, maxBuffer: 1e8 }).catch((e) => {
    throw new Error(`${command} ${args.join(" ")}: ${(e.stderr ?? "") + (e.stdout ?? "") || e.message}`);
  });

/** A process is ours when it is alive and still the command we started: the system reuses pids. */
export const running = (pid: number, mark: string) =>
  spawnSync("ps", ["-ww", "-o", "command=", "-p", String(pid)], { encoding: "utf8" }).stdout.includes(mark);

export async function stop(pid: number, mark: string) {
  if (!running(pid, mark)) return false;
  process.kill(pid);
  for (const end = Date.now() + STOP_MS; running(pid, mark); await sleep(50))
    if (Date.now() > end) process.kill(pid, "SIGKILL");
  return true;
}

export const isFree = (port: number, host = HOST) =>
  new Promise<boolean>((done) => {
    const s = createServer().once("error", () => done(false));
    s.listen(port, host, () => s.close(() => done(true)));
  });

export const freePort = () =>
  new Promise<number>((done) => {
    const s = createServer().listen(0, HOST, () => {
      const { port } = s.address() as { port: number };
      s.close(() => done(LIVE_PORTS.includes(port) ? freePort() : port));
    });
  });

/** The time of the newest file or folder in `paths`; one that is gone counts as changed now. */
export function newest(paths: string[]): number {
  return Math.max(...paths.map((path) => {
    const at = statSync(path, { throwIfNoEntry: false });
    if (!at) return Date.now();
    return at.isDirectory() ? Math.max(at.mtimeMs, newest(readdirSync(path).map((f) => join(path, f)))) : at.mtimeMs;
  }), 0);
}

export const builtAt = (file: string) => statSync(file, { throwIfNoEntry: false })?.mtimeMs ?? 0;

/** Cargo writes what a binary was made from beside it. A copied `target` names another checkout there. */
export function binaryIsStale(root: string, binary: string) {
  if (!existsSync(binary) || !existsSync(`${binary}.d`)) return true;
  const [target, sources] = readFileSync(`${binary}.d`, "utf8").trim().split(": ") as [string, string];
  if (target !== binary) return true;
  // A debug binary reads web/dist from the disk, and .git changes with every commit.
  const code = sources.split(/(?<!\\) /).filter((f) => !f.startsWith(join(root, "web")) && !f.startsWith(join(root, ".git")));
  return newest([...code, join(root, "Cargo.toml"), join(root, "Cargo.lock")]) > builtAt(binary);
}

/** Whether the web app of a checkout is older than its sources, or not built. */
export function webIsStale(root: string) {
  const web = join(root, "web");
  const sources = ["src", "public", "index.html", "vite.config.ts", "package-lock.json"].map((f) => join(web, f));
  return newest(sources) > builtAt(join(web, "dist/index.html"));
}

/** Builds the web app and the debug binary of a checkout, when their sources changed. */
async function build(root: string) {
  const web = join(root, "web");
  if (!existsSync(join(web, "node_modules/.bin/vite"))) {
    say("installing the web dependencies...");
    await runLong("npm", ["ci"], web);
  }
  if (webIsStale(root)) {
    say("building the web app...");
    await runLong("npm", ["run", "build"], web);
  }
  const binary = join(root, "target/debug/zirkular");
  if (binaryIsStale(root, binary)) {
    say("building the server...");
    await runLong("cargo", ["build"], root);
  }
  return binary;
}

/** Copies a folder of this checkout to the one of origin/main, when the filesystem does that for free. */
function clone(folder: string) {
  const to = join(MAIN, folder);
  mkdirSync(join(to, ".."), { recursive: true });
  if (spawnSync("cp", ["-a", "--reflink=always", join(ROOT, folder), to]).status === 0) return;
  rmSync(to, { recursive: true, force: true });
  say(`this filesystem cannot clone ${folder}: origin/main starts without it, which takes longer once`);
}

/** A detached worktree of origin/main, with this checkout's dependencies cloned in where that is free. */
function mainTree() {
  const sha = run("git", ["rev-parse", "origin/main"]).trim();
  if (!existsSync(MAIN)) {
    run("git", ["worktree", "prune"]);
    run("git", ["worktree", "add", "--detach", MAIN, sha]);
    // What cargo needs of the dependencies; the crate itself is built again.
    for (const part of ["deps", "build", ".fingerprint"]) clone(`target/debug/${part}`);
  } else if (run("git", ["rev-parse", "HEAD"], MAIN).trim() !== sha) {
    run("git", ["checkout", "--detach", sha], MAIN);
  }
  const lock = (root: string) => readFileSync(join(root, "web/package-lock.json"), "utf8");
  const modules = join(MAIN, "web/node_modules");
  if (lock(MAIN) !== lock(ROOT)) rmSync(modules, { recursive: true, force: true });
  if (!existsSync(modules)) clone("web/node_modules");
  return MAIN;
}

export const readEnv = (dir: string): Env | null =>
  existsSync(join(dir, "env.json")) ? JSON.parse(readFileSync(join(dir, "env.json"), "utf8")) : null;

const writeEnv = (dir: string, env: Env) => writeFileSync(join(dir, "env.json"), JSON.stringify(env, null, 2), { mode: 0o600 });

export const mark = (home: string) => `--home ${home} serve`;

async function serve(dir: string, binary: string, wanted?: number) {
  const home = join(dir, "home");
  const port = wanted && (await isFree(wanted)) ? wanted : await freePort();
  const log = join(dir, "server.log");
  const out = openSync(log, "w");
  const child = spawn(binary, ["--home", home, "serve", "--bind", HOST, "--port", String(port)], { detached: true, stdio: ["ignore", out, out] });
  child.unref();
  const base = `http://${HOST}:${port}`;
  for (const end = Date.now() + START_MS; ; await sleep(30)) {
    if (await fetch(`${base}/api/health`).then((r) => r.ok, () => false)) break;
    if (child.exitCode !== null || Date.now() > end) {
      child.kill();
      throw new Error(`the server did not start (its data may be from other code: try --fresh)\n${readFileSync(log, "utf8")}`);
    }
  }
  return { base, pid: child.pid!, home, built: builtAt(binary) };
}

/** Demo data in a new home, a server on it, and everyone signed in. */
async function start(dir: string, binary: string): Promise<Env> {
  const home = join(dir, "home");
  rmSync(home, { recursive: true, force: true });
  // Seeded in the temp folder, which is often in memory: the seed waits for the disk many times.
  const temp = mkdtempSync(join(tmpdir(), "zk-scratch-"));
  run(binary, ["--home", temp, "init"]);
  const { members } = JSON.parse(run(binary, ["--home", temp, "seed", "--demo", "--json"]));
  cpSync(temp, home, { recursive: true });
  rmSync(temp, { recursive: true, force: true });

  const env: Env = { ...(await serve(dir, binary)), slug: "", people: {}, agents: {}, issues: {} };
  writeEnv(dir, env); // At once, so `down` finds the server even when the rest fails.
  for (const { id, name, email, password, token } of members) {
    const who = name.split(" ")[0].toLowerCase();
    if (token) {
      env.agents[who] = { id, name, token };
      continue;
    }
    const login = await fetch(`${env.base}/api/login`, {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password }),
    });
    if (!login.ok) throw new Error(`sign in as ${email}: ${login.status} ${await login.text()}`);
    env.people[who] = { id, name, email, cookie: login.headers.get("set-cookie")!.split(";")[0]! };
  }
  const admin = Object.keys(env.people)[0]!;
  env.slug = (await rest(env, admin, "GET", "/api/me")).workspaces[0].slug;
  const issues: { key: string; title: string }[] = await rest(env, admin, "GET", "/api/issues");
  for (const { key, title } of issues.sort((a, b) => a.key.localeCompare(b.key, "en", { numeric: true }))) env.issues[key] = title;
  writeEnv(dir, env);
  return env;
}

/** origin/main on a copy of the data of `now`, made anew each time, so both show the same. */
async function startBefore(now: Env, dir: string): Promise<Env> {
  const old = readEnv(dir);
  if (old) await stop(old.pid, mark(old.home));
  const root = mainTree();
  const binary = await build(root);
  mkdirSync(dir, { recursive: true });
  const migrations = (of: string) => readdirSync(join(of, "src/store/sqlite/migrations")).join();
  if (migrations(root) !== migrations(ROOT)) {
    say("this branch changes the database, so origin/main gets demo data of its own: what you added is not in it");
    return start(dir, binary);
  }
  const home = join(dir, "home");
  rmSync(home, { recursive: true, force: true });
  cpSync(now.home, home, { recursive: true, filter: (f) => !/zirkular\.db(-\w+)?$/.test(f) });
  const { DatabaseSync } = await import("node:sqlite");
  const db = new DatabaseSync(join(now.home, "zirkular.db"), { readOnly: true });
  db.prepare("VACUUM INTO ?").run(join(home, "zirkular.db"));
  db.close();
  const env = { ...now, ...(await serve(dir, binary, old ? Number(new URL(old.base).port) : undefined)) };
  writeEnv(dir, env);
  return env;
}

/**
 * The scratch server of this checkout, built and started when it has to be. It keeps its data until `fresh`.
 * `before` is origin/main beside it, on a copy of the same data. `dir` is a second, separate server.
 */
export async function up({ fresh = false, before = false, dir = SCRATCH } = {}): Promise<Env> {
  const binary = await build(ROOT);
  mkdirSync(dir, { recursive: true });
  let env = readEnv(dir);
  if (env && (fresh || !env.slug || env.built !== builtAt(binary))) await stop(env.pid, mark(env.home));
  if (!env?.slug || fresh) {
    env = await start(dir, binary);
  } else if (!running(env.pid, mark(env.home))) {
    env = { ...env, ...(await serve(dir, binary, Number(new URL(env.base).port))) };
    writeEnv(dir, env);
  }
  return before ? startBefore(env, join(dir, "before")) : env;
}

/** Stops the server of `dir`, and the one of origin/main beside it. Their data stays. */
export async function down(dir = SCRATCH) {
  const stopped: string[] = [];
  for (const env of [readEnv(dir), readEnv(join(dir, "before"))])
    if (env && (await stop(env.pid, mark(env.home)))) stopped.push(env.base);
  return stopped;
}

function headers(env: Env, who: string): Record<string, string> {
  if (env.people[who]) return { Cookie: env.people[who].cookie };
  if (env.agents[who]) return { Authorization: `Bearer ${env.agents[who].token}` };
  throw new Error(`nobody is called ${who}: there are ${[...Object.keys(env.people), ...Object.keys(env.agents)].join(", ")}`);
}

/** One REST call as a person or an agent. Gives the JSON of the answer; throws `Refused` when it says no. */
export async function rest(env: Env, who: string, method: string, path: string, json?: unknown): Promise<any> {
  const answer = await fetch(env.base + path, {
    method,
    headers: { ...headers(env, who), ...(json === undefined ? {} : { "Content-Type": "application/json" }) },
    body: json === undefined ? undefined : JSON.stringify(json),
  });
  const text = await answer.text();
  const body = /json/.test(answer.headers.get("content-type") ?? "") ? JSON.parse(text) : text || null;
  if (!answer.ok) throw new Refused(`${who} ${method} ${path}`, answer.status, body);
  return body;
}

/** One MCP tool call as an agent. Gives what the tool answers; throws `Refused` when it says no. */
export async function tool(env: Env, agent: string, name: string, args: object = {}): Promise<any> {
  const answer = await fetch(`${env.base}/mcp`, {
    method: "POST",
    headers: { ...headers(env, agent), "Content-Type": "application/json", Accept: "application/json, text/event-stream" },
    body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } }),
  });
  const text = await answer.text();
  if (!answer.ok) throw new Refused(`${agent} ${name}`, answer.status, text);
  // The answer is JSON, or a stream whose last event with data is the JSON.
  const last = text.split("\n").filter((l) => /^data: *\{/.test(l)).at(-1);
  const rpc = JSON.parse(last ? last.slice("data:".length) : text);
  const said = rpc.result?.content?.[0]?.text;
  let body = rpc.error ?? said;
  try { body = JSON.parse(said); } catch {}
  if (rpc.error || rpc.result.isError) throw new Refused(`${agent} ${name}`, 0, body);
  return body;
}

export const isKey = (place: string) => /^[A-Z][A-Z0-9]*-\d+$/.test(place);
