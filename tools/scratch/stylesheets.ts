// Every stylesheet of the web app, as the bundle has them: the same rules, the same cascade.
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { ROOT } from "./server.ts";

function read(dir: string): string[] {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return read(path);
    return entry.name.endsWith(".css") ? [readFileSync(path, "utf8")] : [];
  });
}

export function stylesheets(): string {
  return read(join(ROOT, "web/src")).join("\n");
}
