// `just scratch doctor`: whether what runs here is the current build of this checkout, up and signed in.
// It reads only: it builds, starts and stops nothing.
import { join } from "node:path";
import { android } from "./android.ts";
import { binaryIsStale, builtAt, mark, readEnv, rest, ROOT, running, SCRATCH, webIsStale, type Env } from "./server.ts";

export interface Check { name: string; state: "ok" | "fail" | "off"; said: string }

const BINARY = join(ROOT, "target/debug/zirkular");
const HEALTH_MS = 3_000;

const verdict = (name: string, ok: boolean, said: string): Check => ({ name, state: ok ? "ok" : "fail", said });

async function server(env: Env | null): Promise<Check> {
  const no = verdict("server", false, "no server of this checkout runs: just scratch up");
  if (!env?.slug) return no;
  const { hostname, port } = new URL(env.base);
  // The whole start of its command line: this checkout's binary, on this data and this port.
  if (!running(env.pid, `${BINARY} ${mark(env.home)} --bind ${hostname} --port ${port}`)) return no;
  const healthy = await fetch(`${env.base}/api/health`, { signal: AbortSignal.timeout(HEALTH_MS) }).then((r) => r.ok, () => false);
  return healthy ? verdict("server", true, `${env.base}/${env.slug}, pid ${env.pid}, checkout ${ROOT}`) : verdict("server", false, `${env.base} does not answer: just scratch down, then just scratch up`);
}

function build(env: Env): Check {
  const stale = binaryIsStale(ROOT, BINARY) || webIsStale(ROOT) ? "the sources changed since the build" : env.built !== builtAt(BINARY) ? "there is a newer build than the one that runs" : "";
  return verdict("build", !stale, stale ? `${stale}: just scratch up` : "the server runs the build of these sources");
}

async function signIn(env: Env): Promise<Check> {
  const everyone = [...Object.keys(env.people), ...Object.keys(env.agents)];
  const out = (await Promise.all(everyone.map((who) => rest(env, who, "GET", "/api/me").then(() => "", () => who)))).filter(Boolean);
  return verdict("sign-in", !out.length, out.length ? `${out.join(", ")} cannot sign in: just scratch up --fresh (it drops the data)` : everyone.join(", "));
}

/** The checks of the instance in `dir`; the emulator belongs to the one of the checkout. */
export async function doctor(dir = SCRATCH): Promise<Check[]> {
  const env = readEnv(dir);
  const first = await server(env);
  if (first.state !== "ok") return [first];
  return [first, build(env!), await signIn(env!), ...(dir === SCRATCH ? [android.check(env!)] : [])];
}
