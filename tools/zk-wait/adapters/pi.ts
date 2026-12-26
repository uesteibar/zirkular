// zk-wait for Pi: runs zk-wait for the live session and hands it each digest.
//
//   pi -e /path/to/zirkular/tools/zk-wait/adapters/pi.ts    (or link it into ~/.pi/agent/extensions/)
//
// In a session with a screen and $ZIRKULAR_URL set, it starts by itself and watches the claims made as
// `pi:<session id>` ($PI_SESSION_ID in the agent's tool calls). `/zk-wait SESSION [zk-wait options]`
// watches another claim session. zk-wait also needs $ZIRKULAR_TOKEN. Tested with Pi 1.11.0.

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { spawn, type ChildProcess } from "node:child_process";
import { realpathSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const ZK_WAIT = join(dirname(realpathSync(fileURLToPath(import.meta.url))), "..", "zk-wait");
// zk-wait's delivery command: each digest comes back on stdout, closed by a record separator.
const DELIVER = "sh -c 'cat; printf \"\\036\"'";
const SEPARATOR = "\x1e";
const RESTART_MS = 1000;
// The Zirkular skill tells an agent to claim as `<harness>:<id>`.
const claimSession = (ctx: ExtensionContext) => `pi:${ctx.sessionManager.getSessionId()}`;
// The claims are gone, or --timeout: watch again, for the next claim.
const GOES_ON = new Set<number | null>([0, 2]);

export default function (pi: ExtensionAPI) {
  let child: ChildProcess | undefined;
  let timer: ReturnType<typeof setTimeout> | undefined;

  function stop() {
    clearTimeout(timer);
    const running = child;
    child = undefined;
    running?.kill();
  }

  function watch(session: string, options: string[], ctx: ExtensionContext) {
    stop();
    const args = ["--session", session, "--harness-cmd", DELIVER, "--to", "pi", ...options];
    const started = spawn(ZK_WAIT, args, { stdio: ["ignore", "pipe", "pipe"] });
    child = started;
    let digest = "";
    let said = "";
    started.stdout!.setEncoding("utf8").on("data", (data: string) => {
      const parts = (digest + data).split(SEPARATOR);
      digest = parts.pop()!;
      // "steer" reaches a busy agent at its next step; an idle one starts a turn.
      for (const part of parts) pi.sendUserMessage(part.trimEnd(), { deliverAs: "steer" });
    });
    started.stderr!.setEncoding("utf8").on("data", (data: string) => {
      said = (said + data).slice(-2000);
    });
    started.on("error", (error) => {
      said = error.message;
    });
    started.on("close", (code) => {
      if (child !== started) return; // stopped on purpose
      child = undefined;
      if (GOES_ON.has(code)) timer = setTimeout(() => watch(session, options, ctx), RESTART_MS);
      else ctx.ui.notify(`zk-wait stopped: ${said.trim().split("\n").pop() || `exit ${code}`}`, "error");
    });
  }

  pi.on("session_start", (_event, ctx) => {
    // Without a screen (`pi -p`, zk-auto) nothing would be left to wake, and the child would keep Pi open.
    if (ctx.hasUI && process.env.ZIRKULAR_URL) watch(claimSession(ctx), [], ctx);
  });
  pi.on("session_shutdown", () => stop());
  pi.registerCommand("zk-wait", {
    description: "Watch a Zirkular claim session: /zk-wait [SESSION] [zk-wait options]",
    handler: async (args, ctx) => {
      const words = args.trim().split(/\s+/).filter(Boolean);
      const session = words[0] && !words[0].startsWith("-") ? words.shift()! : claimSession(ctx);
      watch(session, words, ctx);
    },
  });
}
