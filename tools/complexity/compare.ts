// One file before and after: which functions the change touched, and what that did to them.
import { LIMITS, type Metric } from "./limits.ts";
import { UNNAMED } from "./language.ts";
import type { Measured } from "./measure.ts";

export type Change = {
  name: string;
  line: number;
  metric: Metric;
  value: number;
  limit: number;
  /** Null when the function, or this measure of it, is new. */
  before: number | null;
};

export type Kind = "new-over-limit" | "got-worse" | "was-over";

export type Finding = Change & { kind: Kind };

export type Comparison = { findings: Finding[]; simpler: Change[] };

/** The names that name one function. Two with none are not the same function for it. */
function namedOnce(functions: Measured[]): Set<string> {
  const times = new Map<string, number>();
  for (const fn of functions) times.set(fn.name, (times.get(fn.name) ?? 0) + 1);
  return new Set([...times].flatMap(([name, count]) => (count === 1 && !name.includes(UNNAMED) ? [name] : [])));
}

/**
 * One to one. Identical source under the same name, then a name that only one function has on each side,
 * then identical source that moved. What is left is new: in doubt, the stricter answer.
 */
function pairs(base: Measured[], head: Measured[]): Map<Measured, Measured> {
  const left = new Set(base);
  const paired = new Map<Measured, Measured>();
  const match = (same: (before: Measured, after: Measured) => boolean): void => {
    for (const after of head.filter((fn) => !paired.has(fn))) {
      const before = [...left].find((candidate) => same(candidate, after));
      if (!before) continue;
      paired.set(after, before);
      left.delete(before);
    }
  };
  const [onceBefore, onceAfter] = [namedOnce(base), namedOnce(head)];
  match((before, after) => before.name === after.name && before.fingerprint === after.fingerprint);
  match((before, after) => before.name === after.name && onceBefore.has(after.name) && onceAfter.has(after.name));
  match((before, after) => before.fingerprint === after.fingerprint);
  return paired;
}

const kindOf = (change: Change): Kind => {
  if (change.before === null) return "new-over-limit";
  return change.value > change.before ? "got-worse" : "was-over";
};

function measures(after: Measured, before: Measured | undefined): Change[] {
  return (Object.keys(after.metrics) as Metric[]).map((metric) => ({
    name: after.name,
    line: after.line,
    metric,
    value: after.metrics[metric]!,
    limit: LIMITS[metric],
    before: before?.metrics[metric] ?? null,
  }));
}

export function compare(base: Measured[], head: Measured[]): Comparison {
  const paired = pairs(base, head);
  const touched = head
    .filter((after) => paired.get(after)?.fingerprint !== after.fingerprint)
    .flatMap((after) => measures(after, paired.get(after)));
  return {
    findings: touched.filter((c) => c.value > c.limit).map((c) => ({ kind: kindOf(c), ...c })),
    simpler: touched.filter((c) => c.before !== null && c.before > c.limit && c.value < c.before),
  };
}
