// `just complexity`: the functions the change touched, against what they were.
import { existsSync, realpathSync } from "node:fs";
import { relative, resolve, sep } from "node:path";
import { parseArgs } from "node:util";
import { check } from "./check.ts";
import { changesSince, mergeBase, repositoryRoot, UsageError, type FileChange } from "./git.ts";
import { markdown, verdictOf } from "./report.ts";

const PASSED = 0;
const FAILED = 1;
const MISUSED = 2;
const USAGE = "Usage: just complexity [--base <ref>] [--json] [<path>...]";
/** `just` runs a recipe at the root of the project, so it says here where it was called from. */
const CALLED_FROM = "COMPLEXITY_CALLED_FROM";

function options(args: string[]) {
  try {
    return parseArgs({
      args,
      options: { base: { type: "string" }, json: { type: "boolean" }, help: { type: "boolean", short: "h" } },
      allowPositionals: true,
    });
  } catch (error) {
    throw new UsageError(`${(error as Error).message}\n${USAGE}`);
  }
}

/** The changes under the given paths; every change when none is given. */
function under(root: string, from: string, paths: string[], commit: string): (change: FileChange) => boolean {
  if (!paths.length) return () => true;
  const changed = changesSince(root, commit).flatMap((change) => [change.path, change.basePath]);
  const wanted = paths.map((path) => {
    const full = resolve(from, path);
    const inside = relative(root, full).split(sep).join("/");
    // A deleted file is not on disk, but it is in the change.
    if (!existsSync(full) && !changed.includes(inside)) throw new UsageError(`There is no file or folder ${path}.`);
    return inside;
  });
  const covers = (file: string | null) =>
    file !== null && wanted.some((path) => path === "" || file === path || file.startsWith(`${path}/`));
  return (change) => covers(change.path) || covers(change.basePath);
}

function main(args: string[]): number {
  const { values, positionals } = options(args);
  if (values.help) {
    console.log(USAGE);
    return PASSED;
  }
  const from = realpathSync(process.env[CALLED_FROM] ?? process.cwd());
  const root = repositoryRoot(from);
  const base = mergeBase(root, values.base);
  const result = check(root, base, under(root, from, positionals, base.commit));
  const verdict = verdictOf(result);
  process.stdout.write(values.json ? `${JSON.stringify({ verdict, ...result }, null, 2)}\n` : markdown(result));
  return verdict === "passed" ? PASSED : FAILED;
}

try {
  process.exitCode = main(process.argv.slice(2));
} catch (error) {
  // Exit 1 means "a function failed", so nothing else may end with it.
  console.error(error instanceof UsageError ? error.message : error);
  process.exitCode = MISUSED;
}
