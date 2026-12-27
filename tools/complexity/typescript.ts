// TypeScript, JavaScript and JSX.
import type { Node } from "web-tree-sitter";
import { calleeName, children, code, elseOf, field, fields, findFunctions, qualified, type Grammar, type Label, type Role } from "./language.ts";

const DECLARATIONS = new Set(["function_declaration", "generator_function_declaration", "method_definition"]);
const FUNCTIONS = new Set([...DECLARATIONS, "function_expression", "generator_function", "arrow_function"]);
/** What may stand between a function and the thing that names it: `memo(forwardRef(fn))`. */
const WRAPPERS = new Set([
  "arguments",
  "call_expression",
  "parenthesized_expression",
  "as_expression",
  "satisfies_expression",
  "non_null_expression",
]);
/** What a call may sit in and still be the whole file. */
const TOP_LEVEL = new Set([
  "program",
  "export_statement",
  "expression_statement",
  "lexical_declaration",
  "variable_declaration",
  "variable_declarator",
  "assignment_expression",
  "unary_expression",
  "await_expression",
  "parenthesized_expression",
]);

function unwrapped(node: Node | null): Node | null {
  return node?.type === "parenthesized_expression" ? unwrapped(code(node)[0] ?? null) : node;
}

function isTopLevel(node: Node): boolean {
  for (let up = node.parent; up; up = up.parent) if (!TOP_LEVEL.has(up.type)) return false;
  return true;
}

/** The function of `(function () { .. })()` around a whole file: what is in it is measured one by one. */
function isFileWrapper(node: Node): boolean {
  let call = node.parent;
  while (call?.type === "parenthesized_expression") call = call.parent;
  if (call?.type !== "call_expression" || unwrapped(field(call, "function"))?.id !== node.id) return false;
  return isTopLevel(call);
}

const HOLDERS: Record<string, string> = {
  variable_declarator: "name",
  public_field_definition: "name",
  pair: "key",
  assignment_expression: "left",
};

const unquoted = (text: string): string => text.replace(/^(['"])(.*)\1$/, "$2");

/** `self.addEventListener('fetch')`, for a function that is only passed on. */
function callName(call: Node): string {
  const first = code(field(call, "arguments") ?? call)[0];
  const callee = calleeName(field(call, "function")?.text ?? "");
  if (callee === "<anonymous>") return callee;
  return `${callee}(${first?.type === "string" ? first.text : ""})`;
}

/** The outermost wrapper around the function: its parent is what holds it. */
export function outermost(node: Node): Node {
  let current = node;
  while (current.parent && WRAPPERS.has(current.parent.type)) current = current.parent;
  return current;
}

type Named = { own: string; bound?: number };

function named(node: Node): Named {
  const own = field(node, "name")?.text;
  if (own && DECLARATIONS.has(node.type)) return { own };
  const wrapped = outermost(node);
  const holder = wrapped.parent;
  const key = holder && HOLDERS[holder.type];
  if (holder && key) return { own: unquoted(field(holder, key)?.text ?? "<anonymous>"), bound: holder.id };
  if (holder?.type === "export_statement") return { own: own ?? "default" };
  if (wrapped.type === "call_expression") return { own: callName(wrapped) };
  return { own: own ?? "<anonymous>" };
}

const isMethod = (node: Node): boolean => node.type === "method_definition" || node.parent?.type === "pair";

function paramCount(node: Node): number {
  if (field(node, "parameter")) return 1;
  const list = field(node, "parameters");
  return list ? code(list).length : 0;
}

function found(node: Node, scope: Label[]) {
  if (!FUNCTIONS.has(node.type) || !field(node, "body") || isFileWrapper(node)) return null;
  const { own, bound } = named(node);
  return { name: qualified(scope, own, bound), node, self: [isMethod(node) ? `this.${own}` : own], params: paramCount(node) };
}

const LABELLED: Record<string, string> = {
  class_declaration: "name",
  abstract_class_declaration: "name",
  class: "name",
  internal_module: "name",
  public_field_definition: "name",
  variable_declarator: "name",
  pair: "key",
};

function isCalledFunction(node: Node | null): boolean {
  if (node?.type !== "call_expression") return false;
  return FUNCTIONS.has(unwrapped(field(node, "function"))?.type ?? "");
}

function label(node: Node): string | null {
  const key = LABELLED[node.type];
  // What an IIFE returns is kept under a name that says nothing about the functions inside it.
  if (!key || isCalledFunction(field(node, "value"))) return null;
  const text = field(node, key)?.text;
  return text ? unquoted(text) : null;
}

const loop = (node: Node): Role => ({ kind: "structure", nested: fields(node, "body"), paths: 1 });
const jump = (node: Node): Role | null =>
  children(node).some((c) => c.type === "statement_identifier") ? { kind: "jump" } : null;

export const isElement = (node: Node): boolean =>
  node.type === "jsx_self_closing_element" || (node.type === "jsx_element" && hasTagName(node));

const hasTagName = (node: Node): boolean => {
  const open = field(node, "open_tag");
  return !!open && !!field(open, "name");
};

const TAGS = new Set(["jsx_opening_element", "jsx_closing_element"]);

const ROLES: Record<string, (node: Node) => Role | null> = {
  if_statement: (node) => ({
    kind: "if",
    conditions: fields(node, "condition"),
    then: field(node, "consequence"),
    otherwise: elseOf(node),
  }),
  for_statement: loop,
  for_in_statement: loop,
  while_statement: loop,
  do_statement: loop,
  catch_clause: loop,
  switch_statement: (node) => ({ kind: "structure", nested: fields(node, "body"), paths: 0 }),
  switch_case: () => ({ kind: "path" }),
  ternary_expression: (node) => ({ kind: "structure", nested: fields(node, "consequence", "alternative"), paths: 1 }),
  jsx_element: (node) =>
    hasTagName(node) ? { kind: "nest", nested: children(node).filter((c) => !TAGS.has(c.type)) } : null,
  break_statement: jump,
  continue_statement: jump,
};

for (const type of FUNCTIONS) ROLES[type] = (node) => ({ kind: "nest", nested: children(node) });

const OPERATORS = new Set(["&&", "||", "??"]);

export const typescript: Grammar = {
  role: (node) => ROLES[node.type]?.(node) ?? null,
  chain(node) {
    if (node.type === "parenthesized_expression") return code(node);
    const operator = node.type === "binary_expression" ? field(node, "operator")?.type : undefined;
    return operator && OPERATORS.has(operator) ? [field(node, "left")!, operator, field(node, "right")!] : null;
  },
  callee: (node) => (node.type === "call_expression" ? (field(node, "function")?.text ?? null) : null),
  find: (root) => findFunctions(root, { skip: () => false, found, label }),
};
