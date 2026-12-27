// Measures what changed, on both sides, and puts the answers together.
import { compare, type Change, type Finding } from "./compare.ts";
import { isGenerated, isSource, isTestModule, type Read } from "./files.ts";
import { changesSince, notCommitted, readAt, readNow, type Base, type FileChange } from "./git.ts";
import { measure, type Measure } from "./measure.ts";

type InFile<T> = T & { path: string };

export type Gap = { path: string; line: number; side: "base" | "now" };

export type Result = {
  base: Base;
  findings: InFile<Finding>[];
  simpler: InFile<Change>[];
  /** Summed cognitive complexity of the files where it changed. */
  files: { path: string; before: number; after: number }[];
  gaps: Gap[];
  /** Measured as they are on disk: a pull request does not have them yet. */
  uncommitted: string[];
};

const NOTHING: Measure = { functions: [], gap: null };

function measureSide(path: string | null, read: Read): Measure {
  if (!path || !isSource(path) || isTestModule(path, read)) return NOTHING;
  const source = read(path);
  return source === null || isGenerated(source) ? NOTHING : measure(path, source);
}

const total = (side: Measure): number => side.functions.reduce((sum, fn) => sum + fn.cognitive, 0);

function add(result: Result, change: FileChange, before: Measure, after: Measure): void {
  const path = (change.path ?? change.basePath)!;
  const { findings, simpler } = compare(before.functions, after.functions);
  result.findings.push(...findings.map((finding) => ({ path, ...finding })));
  result.simpler.push(...simpler.map((change) => ({ path, ...change })));
  if (total(before) !== total(after)) result.files.push({ path, before: total(before), after: total(after) });
  if (before.gap) result.gaps.push({ path: change.basePath!, line: before.gap, side: "base" });
  if (after.gap) result.gaps.push({ path, line: after.gap, side: "now" });
}

const byPlace = (a: { path: string; line?: number }, b: { path: string; line?: number }): number =>
  a.path === b.path ? (a.line ?? 0) - (b.line ?? 0) : a.path < b.path ? -1 : 1;

/** `wanted` says which of the changed files to measure. */
export function check(root: string, base: Base, wanted: (change: FileChange) => boolean): Result {
  const result: Result = { base, findings: [], simpler: [], files: [], gaps: [], uncommitted: [] };
  const pending = notCommitted(root);
  for (const change of changesSince(root, base.commit).filter(wanted)) {
    const before = measureSide(change.basePath, (path) => readAt(root, base.commit, path));
    const after = measureSide(change.path, (path) => readNow(root, path));
    add(result, change, before, after);
    const path = (change.path ?? change.basePath)!;
    if (pending.has(path) && isSource(path)) result.uncommitted.push(path);
  }
  for (const list of [result.findings, result.simpler, result.files, result.gaps]) list.sort(byPlace);
  result.uncommitted.sort();
  return result;
}
