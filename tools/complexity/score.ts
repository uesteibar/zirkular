// Cognitive complexity, by its published definition, and the cyclomatic count beside it.
import type { Node } from "web-tree-sitter";
import { children, type Found, type Grammar, type Role } from "./language.ts";

export type Score = { cognitive: number; cyclomatic: number; nesting: number };

type Tally = Score & { grammar: Grammar; self: string[]; recursive: boolean; counted: Set<number> };

type Of<K extends Role["kind"]> = Extract<Role, { kind: K }>;

function descend(tally: Tally, node: Node, depth: number, nested: Node[] = []): void {
  const down = new Set(nested.map((child) => child.id));
  for (const child of children(node)) walk(tally, child, down.has(child.id) ? depth + 1 : depth);
}

/** A break in the flow costs one, and one more for each level it sits in. An `else if` costs only one. */
function branch(tally: Tally, depth: number, cost: number): void {
  tally.cognitive += cost;
  tally.nesting = Math.max(tally.nesting, depth + 1);
}

function scoreIf(tally: Tally, role: Of<"if">, depth: number, cost: number): void {
  branch(tally, depth, cost);
  tally.cyclomatic += 1;
  for (const condition of role.conditions) walk(tally, condition, depth);
  if (role.then) walk(tally, role.then, depth + 1);
  if (role.otherwise) scoreElse(tally, role.otherwise, depth);
}

function scoreElse(tally: Tally, node: Node, depth: number): void {
  const next = tally.grammar.role(node);
  if (next?.kind === "if") {
    scoreIf(tally, next, depth, 1);
    return;
  }
  tally.cognitive += 1;
  walk(tally, node, depth + 1);
}

const ROLES: { [K in Role["kind"]]: (tally: Tally, node: Node, role: Of<K>, depth: number) => void } = {
  if: (tally, _, role, depth) => scoreIf(tally, role, depth, 1 + depth),
  structure: (tally, node, role, depth) => {
    branch(tally, depth, 1 + depth);
    tally.cyclomatic += role.paths;
    descend(tally, node, depth, role.nested);
  },
  nest: (tally, node, role, depth) => descend(tally, node, depth, role.nested),
  path: (tally, node, _, depth) => {
    tally.cyclomatic += 1;
    descend(tally, node, depth);
  },
  jump: (tally, node, _, depth) => {
    tally.cognitive += 1;
    descend(tally, node, depth);
  },
  skip: () => {},
};

/** The operators of one chain in order, through parentheses. Their nodes are not counted again. */
function operators(tally: Tally, node: Node): string[] {
  const parts = tally.grammar.chain(node);
  if (!parts) return [];
  tally.counted.add(node.id);
  return parts.flatMap((part) => (typeof part === "string" ? [part] : operators(tally, part)));
}

/** One per run of the same operator: `a && b && c` is one, `a && b || c` two. */
function scoreChain(tally: Tally, node: Node): void {
  if (tally.counted.has(node.id)) return;
  const all = operators(tally, node);
  tally.cyclomatic += all.length;
  tally.cognitive += all.filter((operator, i) => operator !== all[i - 1]).length;
}

function walk(tally: Tally, node: Node, depth: number): void {
  scoreChain(tally, node);
  const callee = tally.grammar.callee(node);
  if (callee && tally.self.includes(callee)) tally.recursive = true;
  const role = tally.grammar.role(node);
  if (!role) descend(tally, node, depth);
  else (ROLES[role.kind] as (t: Tally, n: Node, r: Role, d: number) => void)(tally, node, role, depth);
}

export function score(grammar: Grammar, fn: Found): Score {
  const tally: Tally = { grammar, self: fn.self, cognitive: 0, cyclomatic: 1, nesting: 0, recursive: false, counted: new Set() };
  descend(tally, fn.node, 0);
  return {
    cognitive: tally.cognitive + (tally.recursive ? 1 : 0),
    cyclomatic: tally.cyclomatic,
    nesting: tally.nesting,
  };
}
