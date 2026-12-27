import type { Node } from "web-tree-sitter";
import { UNNAMED, children, code, elseOf, field, fields, findFunctions, qualified, type Grammar, type Label, type Role } from "./language.ts";

// `#[cfg(test)]`, `#[cfg(all(test, ..))]`, `#[test]` and `#[tokio::test]`, not `cfg(any(test, ..))`.
const TEST_ATTRIBUTE = /^#!?\[\s*(cfg\s*\(\s*(all\s*\(\s*)?test\b|(\w+::)*test\b)/;

export function isTestOnly(node: Node): boolean {
  for (let before = node.previousNamedSibling; before; before = before.previousNamedSibling) {
    if (before.type === "attribute_item" && TEST_ATTRIBUTE.test(before.text)) return true;
    if (before.type !== "attribute_item" && !before.type.endsWith("comment")) return false;
  }
  return false;
}

const isTestFile = (root: Node): boolean =>
  children(root).some((child) => child.type === "inner_attribute_item" && TEST_ATTRIBUTE.test(child.text));

function label(node: Node): string | null {
  if (node.type === "mod_item" || node.type === "trait_item") return field(node, "name")?.text ?? null;
  if (node.type !== "impl_item") return null;
  const trait = field(node, "trait");
  return `impl ${trait ? `${trait.text} for ` : ""}${field(node, "type")?.text}`;
}

const isMethod = (node: Node): boolean =>
  node.parent?.type === "declaration_list" && ["impl_item", "trait_item"].includes(node.parent.parent?.type ?? "");

function found(node: Node, scope: Label[]) {
  if (node.type !== "function_item" || !field(node, "body")) return null;
  const own = field(node, "name")?.text ?? UNNAMED;
  const self = isMethod(node) ? [`self.${own}`, `Self::${own}`] : [own];
  const params = field(node, "parameters");
  return { name: qualified(scope, own), node, self, params: params ? children(params).filter((p) => p.type === "parameter").length : 0 };
}

const loop = (node: Node): Role => ({ kind: "structure", nested: fields(node, "body"), paths: 1 });
const nest = (node: Node): Role => ({ kind: "nest", nested: children(node) });
const jump = (node: Node): Role | null => (children(node).some((c) => c.type === "label") ? { kind: "jump" } : null);

const ROLES: Record<string, (node: Node) => Role | null> = {
  if_expression: (node) => ({
    kind: "if",
    conditions: fields(node, "condition"),
    then: field(node, "consequence"),
    otherwise: elseOf(node),
  }),
  for_expression: loop,
  while_expression: loop,
  loop_expression: loop,
  match_expression: (node) => ({ kind: "structure", nested: fields(node, "body"), paths: 0 }),
  match_arm: (node) => (field(node, "pattern")?.text === "_" ? null : { kind: "path" }),
  let_declaration: (node) => (field(node, "alternative") ? { kind: "path" } : null),
  closure_expression: nest,
  function_item: nest,
  break_expression: jump,
  continue_expression: jump,
  // The inside of a macro call is tokens, not code.
  token_tree: () => ({ kind: "skip" }),
};

const OPERATORS = new Set(["&&", "||"]);

export const rust: Grammar = {
  role: (node) => ROLES[node.type]?.(node) ?? null,
  chain(node) {
    if (node.type === "parenthesized_expression") return code(node);
    if (node.type === "let_chain") {
      return node.children.filter((c) => c !== null).map((c) => (OPERATORS.has(c.type) ? c.type : c));
    }
    const operator = node.type === "binary_expression" ? field(node, "operator")?.type : undefined;
    return operator && OPERATORS.has(operator) ? [field(node, "left")!, operator, field(node, "right")!] : null;
  },
  callee: (node) => (node.type === "call_expression" ? (field(node, "function")?.text ?? null) : null),
  find: (root) => (isTestFile(root) ? [] : findFunctions(root, { skip: isTestOnly, found, label })),
};
