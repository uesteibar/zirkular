// The shape of a React component: how deep its JSX goes and how much it takes in and keeps.
import type { Node } from "web-tree-sitter";
import { code, field } from "./language.ts";
import type { Metric } from "./limits.ts";
import { propsOf, type Declarations } from "./props.ts";
import { isElement } from "./typescript.ts";

const ELEMENTS = ["jsx_element", "jsx_self_closing_element"];
const STATE_HOOK = /^(React\.)?(useState|useReducer|useEffect|useLayoutEffect|useRef)$/;

function depth(node: Node): number {
  let inner = 0;
  for (const child of code(node)) inner = Math.max(inner, depth(child));
  return inner + (isElement(node) ? 1 : 0);
}

const all = (node: Node, ...types: string[]): Node[] => node.descendantsOfType(types).filter((found) => found !== null);

/** The deepest JSX that one side of a ternary holds by itself. */
function branchWeight(node: Node): number {
  const sides = all(node, "ternary_expression").flatMap((ternary) => [
    field(ternary, "consequence"),
    field(ternary, "alternative"),
  ]);
  return Math.max(0, ...sides.map((side) => (side ? depth(side) : 0)));
}

const stateDensity = (node: Node): number =>
  all(node, "call_expression").filter((call) => STATE_HOOK.test(field(call, "function")?.text ?? "")).length;

/** A capitalised function with JSX in it. */
export const isComponent = (name: string, node: Node): boolean =>
  /^\p{Lu}/u.test(name.split(" > ").at(-1)!) && all(node, ...ELEMENTS, "jsx_fragment").length > 0;

export type Shape = { metrics: Partial<Record<Metric, number>>; types: string };

export function shapeOf(node: Node, declarations: Declarations): Shape {
  const { props, types } = propsOf(node, declarations);
  return {
    metrics: {
      "jsx-depth": depth(node),
      "interface-width": props.size,
      "boolean-props": [...props.values()].filter(Boolean).length,
      "state-density": stateDensity(node),
      "branch-weight": branchWeight(node),
    },
    types,
  };
}
