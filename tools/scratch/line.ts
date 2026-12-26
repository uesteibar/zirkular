// A line to the server that can go wrong. It keeps one port, so the browser or the phone sees one server.
import { createServer, request } from "node:http";
import { freePort, type Env } from "./server.ts";

export type Line = Awaited<ReturnType<typeof line>>;

const isStream = (type = "") => type.startsWith("text/event-stream");
/** What keeps a silent stream open: it passes while the rest is held. */
const isKeepAlive = (chunk: Buffer) => chunk[0] === ":".charCodeAt(0);

export async function line(env: Env) {
  const target = new URL(env.base);
  let mode: "open" | "cut" | "down" = "open";
  let delay = 0;
  let holds: RegExp | null = null;
  let held: (() => void)[] = [];

  const server = createServer((req, res) => {
    if (mode === "cut") return void req.socket.destroy();
    if (mode === "down") return void res.writeHead(502, { "Content-Type": "text/html" }).end("<h1>502 Bad Gateway</h1>");
    const pass = (go: () => void) => void (holds?.test(`${req.method} ${req.url}`) ? held.push(go) : go());
    const headers = { ...req.headers, host: target.host, ...(req.headers.origin && { origin: target.origin }) };
    const out = request(target, { method: req.method, path: req.url, headers }, (answer) => {
      const head = () => { res.writeHead(answer.statusCode!, answer.headers); res.flushHeaders(); };
      const stream = isStream(answer.headers["content-type"]);
      if (stream) head(); else pass(head);
      answer.on("data", (chunk) => (stream && isKeepAlive(chunk) ? res.write(chunk) : pass(() => res.write(chunk))));
      answer.on("end", () => pass(() => res.end()));
      answer.on("error", () => res.destroy());
    });
    out.on("error", () => res.destroy());
    res.on("close", () => out.destroy());
    setTimeout(() => req.pipe(out), delay);
  });
  const port = await freePort();
  await new Promise<void>((done) => server.listen(port, target.hostname, done));

  const drop = (to: typeof mode) => {
    mode = to;
    held = [];
    server.closeAllConnections();
  };
  return {
    /** Use this in place of the server's own `env`. */
    env: { ...env, base: `http://${target.hostname}:${port}` } as Env,
    /** No connection: live streams end and every request fails. */
    cut: () => drop("cut"),
    /** The server restarts behind its proxy: every request gets a 502 page. */
    down: () => drop("down"),
    /** Each request reaches the server `ms` later. */
    slow: (ms: number) => { delay = ms; },
    /** Matching requests reach the server and their answers wait for `mend`, live events too. `cut` loses them. */
    hold: (match = /./) => { holds = match; },
    /** All is well again, and what was held is handed over. */
    mend: () => {
      mode = "open";
      delay = 0;
      holds = null;
      for (const go of held.splice(0)) go();
    },
    close: () => new Promise<void>((done) => { server.close(() => done()); server.closeAllConnections(); }),
  };
}
