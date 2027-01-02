// `just scratch <command>`: the kit from the command line. The same parts as a library: lib.ts.
import { join } from "node:path";
import { parseArgs } from "node:util";
import { android, doctor, down, open, SCRATCH, up, type Env } from "./lib.ts";

const HELP = `just scratch <command>: a throwaway Zirkular on demo data, to look at a change and to try it.

  up [--fresh] [--before]      Build what changed and start the server. Its data stays until --fresh.
                               --before also starts origin/main, on a copy of the same data.
  doctor                       Read only: is what runs current, up and signed in? Fails when it is not.
  down                         Stop the servers and the emulator of this checkout.
  shot <place> <name>          target/pr/<name>-1440.png and <name>-390.png. Prints page errors and overflow.
      --phone | --desktop      only that size        --dark           ask for the dark theme
      --as <person>            unai or ane           --wait <text>    before the picture is taken
      --click <label>          repeat it for more    --before         also <name>-before-*.png, on origin/main

  android up                   Start an emulator, install the debug app and sign it in to the server.
  android ui                   What is on the screen: bounds and labels.
  android tap <label>          Wait for the label and tap it. --nth <n>: the nth from the top, for a label there twice.
  android text <words>         Type where the cursor is.
  android key <name>           BACK, ENTER, DEL...
  android link <place>         Open an issue key or request/<id> in the app.
  android shot <name> [--dark] target/pr/<name>.png, once the screen is still.
  android crashes              Crashes and freezes; fails when there are any.

A place is an issue key (ZIR-15) or a route of the web app (inbox, my, project/<id>).
Cookies and tokens for curl: target/scratch/env.json. For more than this, write a script: tools/scratch/README.md`;

class Usage extends Error {}

const options = {
  fresh: { type: "boolean" }, before: { type: "boolean" }, phone: { type: "boolean" }, desktop: { type: "boolean" }, dark: { type: "boolean" },
  as: { type: "string" }, wait: { type: "string" }, click: { type: "string", multiple: true }, nth: { type: "string" },
} as const;

/** `--nth` as a count from 1, or nothing when it is not given. */
function nth(value: string | undefined) {
  if (value === undefined) return undefined;
  if (!/^[1-9]\d*$/.test(value)) throw new Usage(`--nth takes a whole number from 1, not "${value}"`);
  return Number(value);
}
type Option = keyof typeof options;

function parse() {
  try {
    return parseArgs({ options, allowPositionals: true });
  } catch (e) {
    throw new Usage((e as Error).message);
  }
}

const row = (name: string, values: string[]) => console.log(`${name.padEnd(8)}${values.join("  ")}`);

function show(env: Env) {
  row("url", [`${env.base}/${env.slug}`]);
  row("people", Object.entries(env.people).map(([who, p]) => `${who} (${p.email})`));
  row("agents", Object.keys(env.agents));
  for (const [key, title] of Object.entries(env.issues).slice(0, 4)) row(key, [title]);
  row("env", [join(SCRATCH, "env.json")]);
}

async function shot(place: string, name: string, on: ReturnType<typeof parse>["values"]) {
  const now = await up();
  const envs = on.before ? { "-before": await up({ before: true }), "": now } : { "": now };
  const sizes = [!on.phone && { size: 1440, phone: false }, !on.desktop && { size: 390, phone: true }].filter((s) => !!s);
  if (!sizes.length) throw new Usage("--phone and --desktop leave no size: give one, or none for both");
  const one = async (env: Env, suffix: string, { size, phone }: (typeof sizes)[number]) => {
    const page = await open(env, { phone, dark: on.dark, as: on.as });
    const lines: string[] = [];
    try {
      await page.go(place);
      for (const label of on.click ?? []) await page.click(label);
      if (on.wait) await page.waitFor(on.wait);
      const wide = await page.overflow();
      if (wide > 0) lines.push(`  ${wide} px wider than the screen`);
    } catch (e) {
      lines.push(`  FAILED: ${(e as Error).message}`);
      process.exitCode = 1;
    }
    const file = await page.shot(`${name}${suffix}-${size}`);
    await page.close();
    console.log([file, ...lines, ...page.bad.map((b) => `  ${b}`)].join("\n"));
  };
  await Promise.all(Object.entries(envs).flatMap(([suffix, env]) => sizes.map((size) => one(env, suffix, size))));
}

/** Each command: how many words it takes, the options it knows, and what it does. */
const commands: Record<string, { words: number; takes?: Option[]; does: (words: string[], on: ReturnType<typeof parse>["values"]) => unknown }> = {
  up: {
    words: 0, takes: ["fresh", "before"],
    does: async (_, on) => {
      show(await up({ fresh: on.fresh }));
      if (on.before) row("before", [`${(await up({ before: true })).base} (origin/main)`]);
    },
  },
  down: {
    words: 0,
    does: async () => {
      const stopped = [await android.down(), ...(await down())].filter(Boolean);
      console.log(stopped.length ? `stopped ${stopped.join(", ")}` : "nothing was running");
    },
  },
  doctor: {
    words: 0,
    does: async () => {
      for (const { state, name, said } of await doctor()) {
        console.log(`${state.padEnd(6)}${name.padEnd(9)}${said}`);
        if (state === "fail") process.exitCode = 1;
      }
    },
  },
  shot: { words: 2, takes: ["phone", "desktop", "dark", "as", "wait", "click", "before"], does: ([place, name], on) => shot(place!, name!, on) },
  "android up": { words: 0, does: async () => console.log(`${(await android.up(up())).serial} is signed in`) },
  "android ui": { words: 0, does: async () => { for (const n of await android.phone().ui()) console.log(`[${n.box}] ${n.type === "EditText" ? "(field) " : ""}${n.text}`); } },
  "android tap": { words: 1, takes: ["nth"], does: ([label], on) => { const n = nth(on.nth); return android.phone().tap(label!, { nth: n }); } },
  "android text": { words: 1, does: ([words]) => android.phone().text(words!) },
  "android key": { words: 1, does: async ([name]) => { await android.phone().key(name!); } },
  "android link": { words: 1, does: ([place]) => android.phone().link(place!) },
  "android shot": { words: 1, takes: ["dark"], does: async ([name], on) => console.log(await android.phone().shot(name!, on)) },
  "android crashes": {
    words: 0,
    does: async () => {
      const found = await android.phone().crashes();
      console.log(found.join("\n") || "none");
      if (found.length) process.exitCode = 1;
    },
  },
};

async function main() {
  const { values, positionals } = parse();
  if (!positionals.length) return console.log(HELP);
  const length = positionals[0] === "android" ? 2 : 1;
  const name = positionals.slice(0, length).join(" ");
  const command = commands[name];
  if (!command) throw new Usage(`there is no command "${name}"`);
  const words = positionals.slice(length);
  if (words.length !== command.words) throw new Usage(`"${name}" takes ${command.words} words and got ${words.length}: quote a label with spaces`);
  const odd = Object.keys(values).find((o) => !command.takes?.includes(o as Option));
  if (odd) throw new Usage(`"${name}" does not take --${odd}`);
  await command.does(words, values);
}

main().catch((e: Error) => {
  console.error(e instanceof Usage ? `${e.message}\n\n${HELP}` : e.message);
  process.exitCode = 1;
});
