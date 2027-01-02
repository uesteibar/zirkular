// The Android app in an emulator of its own, paired with the scratch server.
import { execFile, spawn, spawnSync } from "node:child_process";
import { existsSync, mkdirSync, openSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { promisify } from "node:util";
import type { Check } from "./doctor.ts";
import { builtAt, isFree, isKey, newest, rest, ROOT, run, runLong, running, say, SCRATCH, stop, TIMEZONE, type Env } from "./server.ts";

const AVD = process.env.ZK_AVD ?? "zk_pixel";
const PACKAGE = "com.uesteibar.zirkular.debug";
/** The first tab of the app: it is there once the phone is signed in. */
const HOME = "Inbox";
const APK = join(ROOT, "android/app/build/outputs/apk/debug/app-debug.apk");
const STATE = join(SCRATCH, "android.json");
/** Even ports for emulators; the next one up is adb's. Below 5600 is where people start theirs. */
const PORTS = Array.from({ length: 40 }, (_, i) => 5600 + 2 * i);
const BOOT_MS = 180_000;
const LABEL_MS = 10_000;
const PICTURE_MS = 5_000;

/** The share of the screen that a blinking cursor or the clock may change, and the least that another theme does. */
const SAME = 0.002;
const OTHER = 0.2;

interface State { port: number; pid: number; installed: number; paired: string; slug: string }
export interface Node { text: string; type: string; box: [number, number, number, number] }

const readState = (): State | null => (existsSync(STATE) ? JSON.parse(readFileSync(STATE, "utf8")) : null);
const writeState = (s: State) => writeFileSync(STATE, JSON.stringify(s), { mode: 0o600 });
const mark = (s: State) => `-port ${s.port} `;

const plain = (s: string) => s.replace(/&#(\d+);/g, (_, d) => String.fromCodePoint(Number(d))).replace(/&lt;/g, "<").replace(/&gt;/g, ">")
  .replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&amp;/g, "&").replace(/\u200b/g, "");

/** What `uiautomator dump` wrote: everything with a label, and every text field. */
export function parseUi(xml: string): Node[] {
  return [...xml.matchAll(/<node ([^>]*?)\/?>/g)].map((m) => {
    const at = (name: string) => plain(m[1]!.match(new RegExp(`(?:^| )${name}="([^"]*)"`))?.[1] ?? "");
    return { text: at("text") || at("content-desc"), type: at("class").split(".").at(-1)!, box: at("bounds").match(/-?\d+/g)!.map(Number) as Node["box"] };
  }).filter((n) => n.text || n.type === "EditText");
}

/** The nodes with this label, from the top: the whole label if any has it, else a part of it in any case. */
function matches(nodes: Node[], label: string) {
  const whole = nodes.filter((n) => n.text === label);
  return whole.length ? whole : nodes.filter((n) => n.text.toLowerCase().includes(label.toLowerCase()));
}

/** The `nth` node with this label, counted from 1 (see `matches`). */
export const find = (nodes: Node[], label: string, nth = 1) => matches(nodes, label)[nth - 1];

/** Reads the screen until the `nth` node with this label is there. Without `nth` it takes the top one, and says so when
 * there are more: a label and a button can share the text. */
async function seek(ui: () => Promise<Node[]>, label: string, nth?: number) {
  let nodes: Node[] = [];
  let all: Node[] = [];
  for (const end = Date.now() + LABEL_MS; Date.now() < end && all.length < (nth ?? 1); ) {
    nodes = await ui();
    all = matches(nodes, label);
  }
  const node = all[(nth ?? 1) - 1];
  if (!node) {
    const seen = all.length ? `"${label}" is on the screen ${all.length} times, not ${nth}` : `nothing is called "${label}"`;
    throw new Error(`${seen}. On the screen: ${nodes.map((n) => n.text).filter(Boolean).join(" | ")}`);
  }
  if (!nth && all.length > 1) console.error(`"${label}" is on the screen ${all.length} times: took the top one. Give nth for another.`);
  return node;
}

/** Which share of two raw screens differs, by one pixel in 16. */
function changed(a: Buffer, b: Buffer) {
  const step = 4 * 16;
  let n = 0;
  for (let i = 0; i < a.length; i += step) if (a[i] !== b[i]) n++;
  return n / (a.length / step);
}

/** Never blocks: a line in the same script has to answer the phone meanwhile. */
const exec = promisify(execFile);

/** Quoted for the shell of the device. */
const quote = (s: string) => `'${s.replace(/'/g, `'\\''`)}'`;

function driver(serial: string, slug: string) {
  const raw = async (...args: string[]) => (await exec("adb", ["-s", serial, ...args], { encoding: "buffer", maxBuffer: 1e8 })).stdout;
  const adb = async (...args: string[]) => String(await raw(...args));
  const shell = (command: string) => adb("shell", command);
  const screen = (...format: string[]) => raw("exec-out", "screencap", ...format);

  async function ui() {
    for (const end = Date.now() + LABEL_MS; Date.now() < end; await sleep(100)) {
      const xml = await adb("exec-out", "uiautomator", "dump", "/dev/tty");
      if (xml.startsWith("<?xml")) return parseUi(xml);
    }
    throw new Error("the screen cannot be read: something on it keeps moving, or another uiautomator runs");
  }
  const waitFor = (label: string, nth?: number) => seek(ui, label, nth);
  /** Waits until the screen stops moving, and, given `old`, until it is another one. */
  async function still(old?: Buffer) {
    let last = await screen();
    for (const end = Date.now() + PICTURE_MS; Date.now() < end; ) {
      const next = await screen();
      if (changed(last, next) < SAME && (!old || changed(old, next) > OTHER)) return next;
      last = next;
    }
    return last;
  }
  return {
    serial,
    adb,
    /** The labels on the screen, with their bounds. */
    ui,
    waitFor,
    /** Waits for a label and taps it: the `nth` from the top when it is there more than once. */
    async tap(label: string, { nth }: { nth?: number } = {}) {
      const [x1, y1, x2, y2] = (await waitFor(label, nth)).box;
      await shell(`input tap ${(x1 + x2) >> 1} ${(y1 + y2) >> 1}`);
    },
    /** Types where the cursor is. */
    async text(words: string) {
      if (/[^ -~]/.test(words)) throw new Error("adb can type plain ASCII only");
      await shell(`input text ${quote(words.replace(/ /g, "%s"))}`);
    },
    /** Presses a key by its Android name: BACK, ENTER, DEL... */
    key: (name: string) => shell(`input keyevent ${quote(name)}`),
    /** Opens an issue key, `request/<id>` or a whole zirkular:// link: the app has links to nothing else. */
    async link(place: string) {
      const path = isKey(place) ? `issue/${place}` : place.replace(/^\//, "");
      if (!/^zirkular:\/\/|^(issue|request)\//.test(path)) throw new Error(`the app has no link to "${place}": give an issue key or request/<id>, and tap your way from there`);
      const url = path.includes("://") ? path : `zirkular://w/${slug}/${path}`;
      const said = await shell(`am start -W -a android.intent.action.VIEW -d ${quote(url)} ${PACKAGE}`);
      if (said.includes("Error")) throw new Error(`${url}: ${said}`);
    },
    /** One picture in `target/pr/`, or at a path of your own, once the screen is still. */
    async shot(name: string, { dark = false } = {}) {
      const file = name.includes("/") ? name : join(ROOT, "target/pr", `${name}.png`);
      mkdirSync(join(file, ".."), { recursive: true });
      const light = await still();
      if (dark) await shell("cmd uimode night yes");
      if (dark) await still(light);
      writeFileSync(file, await screen("-p"));
      if (dark) await shell("cmd uimode night no");
      return file;
    },
    /** Crashes and freezes of the app since the emulator started. */
    async crashes() {
      const log = (await adb("logcat", "-d")).split("\n");
      return log.filter((l, i) => l.includes("ANR in com.uesteibar") || (l.includes("FATAL EXCEPTION") && log[i + 1]?.includes("com.uesteibar")))
        .concat(log.filter((l) => / E AndroidRuntime: (?!FATAL|Process)\S/.test(l)));
    },
  };
}
export type Phone = ReturnType<typeof driver>;

function apkIsStale() {
  const sources = ["app/src/main", "app/src/debug", "changelog.json", "app/build.gradle.kts", "build.gradle.kts", "gradle.properties", "gradle"].map((f) => join(ROOT, "android", f));
  return newest(sources.filter(existsSync)) > builtAt(APK);
}

async function build() {
  if (!apkIsStale()) return;
  say("building the Android app...");
  await runLong("./gradlew", ["assembleDebug", "-q"], join(ROOT, "android"));
}

function checkSdk() {
  for (const command of ["adb", "emulator"])
    if (spawnSync("which", [command]).status !== 0) throw new Error(`no ${command} on the PATH: set ANDROID_HOME, and add its platform-tools and emulator folders to the PATH`);
  const avds = run("emulator", ["-list-avds"]).split("\n");
  if (!avds.includes(AVD)) throw new Error(`there is no virtual device ${AVD} here: name one with ZK_AVD, of: ${avds.filter(Boolean).join(", ") || "none"}`);
}

async function boot(): Promise<State> {
  let port: number | undefined;
  for (const p of PORTS) if ((await isFree(p)) && (await isFree(p + 1))) { port = p; break; }
  if (!port) throw new Error("no free port for an emulator");
  say(`starting emulator-${port}...`);
  const log = join(SCRATCH, "emulator.log");
  const out = openSync(log, "w");
  // A cold start takes half the time of loading the saved state, which is gigabytes, and is the same every time.
  const child = spawn("emulator", ["-avd", AVD, "-port", String(port), "-read-only", "-no-snapshot", "-timezone", TIMEZONE, "-no-window", "-no-audio", "-no-boot-anim", "-gpu", "swiftshader_indirect"], { detached: true, stdio: ["ignore", out, out] });
  child.unref();
  const state: State = { port, pid: child.pid!, installed: 0, paired: "", slug: "" };
  writeState(state);
  const booted = () => spawnSync("adb", ["-s", `emulator-${port}`, "shell", "getprop sys.boot_completed; pm path android"], { encoding: "utf8" }).stdout;
  for (const end = Date.now() + BOOT_MS; !/^1\s+package:/.test(booted()); await sleep(300))
    if (child.exitCode !== null || Date.now() > end) {
      await stopEmulator();
      throw new Error(`the emulator did not start\n${readFileSync(log, "utf8").split("\n").slice(-15).join("\n")}`);
    }
  return state;
}

async function stopEmulator() {
  const state = readState();
  return state && (await stop(state.pid, mark(state))) ? `emulator-${state.port}` : null;
}

export const android = {
  /**
   * The app in our emulator, signed in to `server` (a line's `env` too): starts, installs and pairs what is not yet.
   * Give it the promise of `up()`, and the server, the app and the emulator get ready at the same time.
   */
  async up(server: Env | Promise<Env>, { as }: { as?: string } = {}): Promise<Phone> {
    checkSdk();
    const old = readState();
    const isUp = old && running(old.pid, mark(old));
    const [env, booted] = await Promise.all([server, isUp ? old : boot(), build()]);
    let state = booted;
    as ??= Object.keys(env.people)[0]!;
    const phone = driver(`emulator-${state.port}`, env.slug);
    if (state.installed !== builtAt(APK)) {
      await phone.adb("install", "-r", APK).catch(async (e: Error) => {
        if (!e.message.includes("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) throw e;
        // The virtual device came with the app signed by another key. This emulator keeps nothing, so that one can go.
        await phone.adb("uninstall", PACKAGE);
        await phone.adb("install", APK);
      });
      writeState((state = { ...state, installed: builtAt(APK) }));
    }
    const { port } = new URL(env.base);
    const paired = `${env.base} ${env.people[as]!.id}`;
    await phone.adb("reverse", `tcp:${port}`, `tcp:${port}`);
    if (state.paired !== paired) {
      await phone.adb("shell", `pm clear ${PACKAGE} && pm grant ${PACKAGE} android.permission.POST_NOTIFICATIONS`);
      const { code } = await rest(env, as, "POST", "/api/devices/pairing-codes", {});
      await phone.link(`zirkular://pair?server=${encodeURIComponent(`http://localhost:${port}`)}&code=${code}`);
      await phone.waitFor(HOME);
      writeState((state = { ...state, paired, slug: env.slug }));
    }
    return phone;
  },
  /** The emulator that `up` started. */
  phone(): Phone {
    const state = readState();
    if (!state || !running(state.pid, mark(state))) throw new Error("no emulator runs: start it with `just scratch android up`");
    return driver(`emulator-${state.port}`, state.slug);
  },
  down: stopEmulator,
  /** Whether the emulator of this checkout runs, reaches `env` and has the current app. Reads only. */
  check(env: Env): Check {
    const no = (state: Check["state"], said: string): Check => ({ name: "android", state, said });
    const s = readState();
    if (!s || !running(s.pid, mark(s))) return no("off", "no emulator runs (just scratch android up)");
    const adb = (...args: string[]) => spawnSync("adb", ["-s", `emulator-${s.port}`, ...args], { encoding: "utf8" }).stdout ?? "";
    const again = "run just scratch android up";
    if (adb("get-state").trim() !== "device") return no("fail", `emulator-${s.port} does not answer adb: run just scratch down, then just scratch android up`);
    if (apkIsStale() || s.installed !== builtAt(APK)) return no("fail", `the installed app is not the build of these sources: ${again}`);
    if (!s.paired.startsWith(`${env.base} `)) return no("fail", `the app is not signed in to ${env.base}: ${again}`);
    if (!adb("reverse", "--list").includes(`tcp:${new URL(env.base).port} `)) return no("fail", `the emulator has no route to the server: ${again}`);
    return no("ok", `emulator-${s.port}: current app, signed in`);
  },
};
