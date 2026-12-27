import type { Node } from "web-tree-sitter";
import { calleeName, children, code, field, fields, findFunctions, qualified, type Grammar, type Label, type Role } from "./language.ts";

const has = (node: Node, type: string): Node | undefined => children(node).find((child) => child.type === type);

/** The named children between two tokens of `node`, or after the first one. */
function between(node: Node, from: string, to?: string): Node[] {
  const all = node.children.filter((child) => child !== null);
  const start = all.findIndex((child) => child.type === from);
  if (start < 0) return [];
  const end = to ? all.findIndex((child, i) => i > start && child.type === to) : -1;
  return all.slice(start + 1, end < 0 ? undefined : end).filter((c) => c.isNamed && !c.type.endsWith("comment"));
}

/** Each kind of function, and whether this one has code. */
const BODIES: Record<string, (node: Node) => boolean> = {
  function_declaration: (node) => !!has(node, "function_body"),
  getter: (node) => !!has(node, "function_body"),
  setter: (node) => !!has(node, "function_body"),
  secondary_constructor: (node) => !!has(node, "block"),
  anonymous_initializer: () => true,
  anonymous_function: () => true,
  lambda_literal: () => true,
};

function propertyName(property: Node | null): string | undefined {
  const declared = property && has(property, "variable_declaration");
  return declared ? children(declared)[0]?.text : undefined;
}

/** `Modifier.glow` for an extension, else `glow`. */
function functionName(node: Node): string {
  const name = field(node, "name");
  const dot = name?.previousSibling;
  const receiver = dot?.type === "." ? dot.previousNamedSibling : null;
  return `${receiver ? `${receiver.text}.` : ""}${name?.text ?? "<anonymous>"}`;
}

type Named = { own: string; bound?: number };

/** `Item` of `Item("a") { .. }`, which the grammar reads as a call of a call. */
function calledBy(call: Node): string {
  let callee: Node | undefined = call;
  while (callee?.type === "call_expression") callee = children(callee)[0];
  return callee?.text ?? "";
}

/** A lambda outside any function: the property or parameter that keeps it, or the call it is passed to. */
function lambdaName(node: Node): Named {
  for (let up = node.parent; up; up = up.parent) {
    if (up.type === "property_declaration") return { own: propertyName(up) ?? "<anonymous>", bound: up.id };
    if (up.type === "class_parameter") return { own: children(up).find((c) => c.type === "identifier")?.text ?? "<anonymous>" };
    if (up.type === "call_expression") return { own: `${calleeName(calledBy(up))}()` };
  }
  return { own: "<anonymous>" };
}

function accessor(suffix: string): (node: Node) => Named {
  return (node) => ({ own: `${propertyName(node.parent) ?? "<anonymous>"}.${suffix}`, bound: node.parent?.id });
}

const NAMES: Record<string, (node: Node) => Named> = {
  function_declaration: (node) => ({ own: functionName(node) }),
  getter: accessor("get"),
  setter: accessor("set"),
  secondary_constructor: () => ({ own: "constructor" }),
  anonymous_initializer: () => ({ own: "init" }),
  anonymous_function: lambdaName,
  lambda_literal: lambdaName,
};

function paramCount(node: Node): number {
  const list = has(node, "function_value_parameters");
  return list ? children(list).filter((c) => c.type === "parameter").length : 0;
}

function found(node: Node, scope: Label[]) {
  if (!BODIES[node.type]?.(node)) return null;
  const { own, bound } = NAMES[node.type]!(node);
  return { name: qualified(scope, own, bound), node, self: [own, `this.${own}`], params: paramCount(node) };
}

const LABELS: Record<string, (node: Node) => string | undefined> = {
  class_declaration: (node) => field(node, "name")?.text,
  object_declaration: (node) => field(node, "name")?.text,
  companion_object: (node) => field(node, "name")?.text ?? "Companion",
  property_declaration: propertyName,
};

const loop = (nested: Node[]): Role => ({ kind: "structure", nested, paths: 1 });
const nest = (node: Node): Role => ({ kind: "nest", nested: children(node) });

const ROLES: Record<string, (node: Node) => Role | null> = {
  if_expression: (node) => ({
    kind: "if",
    conditions: fields(node, "condition"),
    then: between(node, ")", "else")[0] ?? null,
    otherwise: between(node, "else")[0] ?? null,
  }),
  for_statement: (node) => loop(between(node, ")")),
  while_statement: (node) => loop(between(node, ")")),
  do_while_statement: (node) => loop(between(node, "do", "while")),
  catch_block: (node) => loop(code(node).filter((c) => c.type === "block")),
  when_expression: (node) => ({ kind: "structure", nested: code(node).filter((c) => c.type === "when_entry"), paths: 0 }),
  when_entry: (node) => (node.children.some((c) => c?.type === "else") ? null : { kind: "path" }),
  function_declaration: nest,
  anonymous_function: nest,
  lambda_literal: nest,
  // `break@loop` and `continue@loop`; a `return@forEach` is not a jump.
  labeled_expression: (node) => (/^(break|continue)@/.test(node.text) ? { kind: "jump" } : null),
};

const OPERATORS = new Set(["&&", "||", "?:"]);

export const kotlin: Grammar = {
  role: (node) => ROLES[node.type]?.(node) ?? null,
  chain(node) {
    if (node.type === "parenthesized_expression") return code(node);
    const operator = node.type === "binary_expression" ? field(node, "operator")?.type : undefined;
    return operator && OPERATORS.has(operator) ? [field(node, "left")!, operator, field(node, "right")!] : null;
  },
  callee: (node) => (node.type === "call_expression" ? (children(node)[0]?.text ?? null) : null),
  find: (root) => findFunctions(root, { skip: () => false, found, label: (node) => LABELS[node.type]?.(node) ?? null }),
};
