import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { join } from "node:path";

/** Something the person running the command can put right. */
export class UsageError extends Error {}

const MOST_OUTPUT = 256 * 1024 * 1024;
const DEFAULT_BASES = ["origin/main", "main"];

function git(cwd: string, ...args: string[]): string {
  return execFileSync("git", args, { cwd, encoding: "utf8", maxBuffer: MOST_OUTPUT, stdio: ["ignore", "pipe", "pipe"] });
}

/** Null when git says no. */
function ask(cwd: string, ...args: string[]): string | null {
  try {
    return git(cwd, ...args).trim();
  } catch {
    return null;
  }
}

export function repositoryRoot(cwd: string): string {
  const root = ask(cwd, "rev-parse", "--show-toplevel");
  if (root) return root;
  throw new UsageError(`${cwd} is not a git repository. Run it inside a checkout of the project.`);
}

const exists = (root: string, ref: string): boolean =>
  ask(root, "rev-parse", "--verify", "--quiet", "--end-of-options", `${ref}^{commit}`) !== null;

export type Base = { ref: string; commit: string };

/** Where this branch left `ref`: the default is `origin/main`, else `main`. */
export function mergeBase(root: string, asked?: string): Base {
  const ref = asked ?? DEFAULT_BASES.find((candidate) => exists(root, candidate));
  if (!ref) throw new UsageError("There is no origin/main or main to compare with. Pass --base <ref>.");
  if (!exists(root, ref)) {
    throw new UsageError(`${ref} is not a commit here. Run git fetch, or pass another --base <ref>.`);
  }
  const commit = ask(root, "merge-base", "HEAD", ref);
  if (!commit) throw new UsageError(`HEAD and ${ref} have no history in common. Pass another --base <ref>.`);
  return { ref, commit };
}

/** A file's path now and in the base. Null on the side where there is no file. */
export type FileChange = { path: string | null; basePath: string | null };

const nulSeparated = (output: string): string[] => output.split("\0").slice(0, -1);

function tracked(root: string, commit: string): FileChange[] {
  const output = nulSeparated(git(root, "diff", "--no-ext-diff", "-M", "--name-status", "-z", commit, "--"));
  const changes: FileChange[] = [];
  for (let i = 0; i < output.length; ) {
    const status = output[i++]![0]!;
    const first = output[i++]!;
    const second = status === "R" || status === "C" ? output[i++]! : first;
    changes.push({
      path: status === "D" ? null : second,
      basePath: status === "A" || status === "C" ? null : first,
    });
  }
  return changes;
}

/** Everything that differs from the base: committed, not committed and untracked. */
export function changesSince(root: string, commit: string): FileChange[] {
  const changes = tracked(root, commit);
  const removed = new Map(changes.filter((c) => c.path === null).map((c) => [c.basePath, c]));
  for (const path of nulSeparated(git(root, "ls-files", "--others", "--exclude-standard", "-z"))) {
    // Taken out of the index but still here.
    const gone = removed.get(path);
    if (gone) gone.path = path;
    else changes.push({ path, basePath: null });
  }
  return changes;
}

/** The paths whose content is not in a commit yet. */
export function notCommitted(root: string): Set<string> {
  const changed = nulSeparated(git(root, "diff", "--no-ext-diff", "--no-renames", "--name-only", "-z", "HEAD", "--"));
  return new Set([...changed, ...nulSeparated(git(root, "ls-files", "--others", "--exclude-standard", "-z"))]);
}

export function readNow(root: string, path: string): string | null {
  try {
    return readFileSync(join(root, path), "utf8");
  } catch {
    return null;
  }
}

export function readAt(root: string, commit: string, path: string): string | null {
  try {
    return git(root, "cat-file", "blob", `${commit}:${path}`);
  } catch {
    return null;
  }
}
