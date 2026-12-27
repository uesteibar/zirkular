// What the walkers need to know about a language.
import type { Node } from "web-tree-sitter";

export type Role =
  | { kind: "if"; conditions: Node[]; then: Node | null; otherwise: Node | null }
  /** Breaks the flow: +1 and the depth. `nested` are the children one level down. */
  | { kind: "structure"; nested: Node[]; paths: number }
  /** Opens a level and scores nothing. */
  | { kind: "nest"; nested: Node[] }
  /** One more path for the cyclomatic count, and nothing else. */
  | { kind: "path" }
  | { kind: "jump" }
  | { kind: "skip" };

export type Found = {
  name: string;
  node: Node;
  /** The ways this function writes a call to itself. */
  self: string[];
  params: number;
};

export type Grammar = {
  role(node: Node): Role | null;
  /** A chain of logical operators as operands and operators, in order. Null for anything else. */
  chain(node: Node): (Node | string)[] | null;
  /** What a call calls, as written. */
  callee(node: Node): string | null;
  find(root: Node): Found[];
};

export const children = (node: Node): Node[] => node.namedChildren.filter((child) => child !== null);

const isComment = (node: Node): boolean => node.type.endsWith("comment");

export const code = (node: Node): Node[] => children(node).filter((child) => !isComment(child));

export const field = (node: Node, name: string): Node | null => node.childForFieldName(name);

export const fields = (node: Node, ...names: string[]): Node[] =>
  names.map((name) => field(node, name)).filter((child) => child !== null);

/** What follows the `else` of an `if` whose `alternative` field is an else clause. */
export function elseOf(node: Node): Node | null {
  const clause = field(node, "alternative");
  return clause ? (code(clause)[0] ?? null) : null;
}

/** The name of a function that nothing names. */
export const UNNAMED = "<anonymous>";

const PLAIN_CALLEE = /^[\p{L}\p{N}_$.?!]+$/u;
const LAST_MEMBER = /\.\s*([\p{L}_$][\p{L}\p{N}_$]*)$/u;

/**
 * `items.forEach` as written. Of a chain with code in it only `.then`: a name that holds that code would
 * change with it, and the function would no longer pair with what it was.
 */
export function calleeName(callee: string): string {
  if (PLAIN_CALLEE.test(callee)) return callee;
  const last = LAST_MEMBER.exec(callee)?.[1];
  return last ? `.${last}` : UNNAMED;
}

export type Label = { id: number; text: string };

export type Scopes = {
  /** Test code: neither it nor anything in it is measured. */
  skip(node: Node): boolean;
  /** The function this node is, with the labels of the scopes around it. */
  found(node: Node, scope: Label[]): Found | null;
  /** What the node adds to the names of the functions in it. */
  label(node: Node): string | null;
};

/** `Outer > inner`. `bound` is the holder that already gave the function its name. */
export function qualified(scope: Label[], own: string, bound?: number): string {
  const around = scope.filter((label) => label.id !== bound).map((label) => label.text);
  return [...around, own].map((part) => part.replace(/\s+/g, " ")).join(" > ");
}

/** Every outermost function under `root`: what is inside a function belongs to it. */
export function findFunctions(root: Node, scopes: Scopes): Found[] {
  const found: Found[] = [];
  const visit = (node: Node, scope: Label[]): void => {
    if (scopes.skip(node)) return;
    const fn = scopes.found(node, scope);
    if (fn) {
      found.push(fn);
      return;
    }
    const text = scopes.label(node);
    const inner = text ? [...scope, { id: node.id, text }] : scope;
    for (const child of children(node)) visit(child, inner);
  };
  visit(root, []);
  return found;
}
