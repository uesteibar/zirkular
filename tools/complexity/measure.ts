// One source file: its functions, what each one scores, and where the grammar gave up.
import type { Node } from "web-tree-sitter";
import { isComponent, shapeOf } from "./components.ts";
import { kotlin } from "./kotlin.ts";
import type { Found, Grammar } from "./language.ts";
import type { Metric } from "./limits.ts";
import { asWritten, firstError, parse } from "./parse.ts";
import { declarationsIn, type Declarations } from "./props.ts";
import { rust } from "./rust.ts";
import { score } from "./score.ts";
import { typescript } from "./typescript.ts";

const GRAMMARS: Record<string, Grammar> = {
  rs: rust,
  kt: kotlin,
  ts: typescript,
  tsx: typescript,
  js: typescript,
  jsx: typescript,
  mjs: typescript,
};

export const extensionOf = (path: string): string => path.slice(path.lastIndexOf(".") + 1);

export const isMeasurable = (path: string): boolean => Object.hasOwn(GRAMMARS, extensionOf(path));

export type Measured = {
  name: string;
  line: number;
  cognitive: number;
  cyclomatic: number;
  nesting: number;
  lines: number;
  params: number;
  /** What the limits are about. */
  metrics: Partial<Record<Metric, number>>;
  /** The same for the same code, wherever it is indented. */
  fingerprint: string;
};

export type Measure = { functions: Measured[]; gap: number | null };

function dedented(text: string): string {
  const [first, ...rest] = text.split("\n");
  const indents = rest.filter((line) => line.trim()).map((line) => line.length - line.trimStart().length);
  const common = indents.length ? Math.min(...indents) : 0;
  return [first, ...rest.map((line) => line.slice(common))].join("\n");
}

/** The type declarations of a file that can hold components, else null. */
type Types = Declarations | null;

function componentShape(name: string, node: Node, types: Types) {
  return types && isComponent(name, node) ? shapeOf(node, types) : { metrics: {}, types: "" };
}

function measured(grammar: Grammar, fn: Found, source: string, types: Types): Measured {
  const { node, params } = fn;
  const name = asWritten(fn.name);
  const scored = score(grammar, fn);
  const shape = componentShape(name, node, types);
  return {
    name,
    line: node.startPosition.row + 1,
    ...scored,
    lines: node.endPosition.row - node.startPosition.row + 1,
    params,
    metrics: { cognitive: scored.cognitive, ...shape.metrics },
    fingerprint: [name.split(" > ").at(-1), dedented(source.slice(node.startIndex, node.endIndex)), shape.types].join("\n"),
  };
}

export function measure(path: string, source: string): Measure {
  const extension = extensionOf(path);
  const grammar = GRAMMARS[extension]!;
  const tree = parse(extension, source);
  try {
    const types = extension === "tsx" || extension === "jsx" ? declarationsIn(tree.rootNode) : null;
    const functions = grammar.find(tree.rootNode).map((fn) => measured(grammar, fn, source, types));
    return { functions, gap: firstError(tree.rootNode) };
  } finally {
    tree.delete();
  }
}
