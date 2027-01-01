// The extension that the turns of zk-auto load into Pi: how `steer` reaches the model. At the end of each
// message of the model it runs the hook of _mailbox.py, and queues what that gives as a steering message.
import { execFileSync } from "node:child_process";

const FAILED = ["error", "aborted"]; // the model did not answer, so nothing is read and nothing goes in

export default function (pi) {
  pi.on("turn_end", (event, ctx) => {
    const { ZK_AUTO_PYTHON: python, ZK_AUTO_HOOK: hook } = process.env;
    if (!hook || FAILED.includes(event.message.stopReason)) return;
    const input = JSON.stringify({
      session_id: ctx.sessionManager.getSessionId(),
      // without a tool call the answer is over: a message would start another
      hook_event_name: event.toolResults.length ? "turn_end" : "Stop",
    });
    const output = execFileSync(python, ["-I", hook], { input, encoding: "utf8" });
    if (output) pi.sendUserMessage(JSON.parse(output).hookSpecificOutput.additionalContext, { deliverAs: "steer" });
  });
}
