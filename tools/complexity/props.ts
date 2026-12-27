// The props of a component: from its props type when this file declares it, else from the names it
// takes apart.
import type { Node } from "web-tree-sitter";
import { code, field } from "./language.ts";
import { outermost } from "./typescript.ts";

/** The interfaces and type aliases of one file. */
export type Declarations = Map<string, Node[]>;

export function declarationsIn(root: Node): Declarations {
  const found: Declarations = new Map();
  for (const node of root.descendantsOfType(["interface_declaration", "type_alias_declaration"])) {
    const name = node && field(node, "name")?.text;
    if (name) found.set(name, [...(found.get(name) ?? []), node]);
  }
  return found;
}

/** A prop's name, and whether it is typed `boolean`. */
type Props = Map<string, boolean>;

type Reading = { declarations: Declarations; seen: Set<number>; types: string[]; complete: boolean };

const add = (props: Props, name: string, boolean: boolean): void => {
  props.set(name, boolean || (props.get(name) ?? false));
};

const merged = (props: Props, more: Props): Props => {
  for (const [name, boolean] of more) add(props, name, boolean);
  return props;
};

const together = (reading: Reading, nodes: Node[]): Props =>
  nodes.reduce<Props>((props, node) => merged(props, resolve(reading, node)), new Map());

const EMPTY = new Set(["undefined", "null"]);

function leaves(type: Node): string[] {
  return type.type === "union_type" ? code(type).flatMap(leaves) : [type.text];
}

function isBoolean(member: Node): boolean {
  const annotation = field(member, "type");
  const type = annotation && code(annotation)[0];
  if (!type) return false;
  const named = leaves(type).filter((leaf) => !EMPTY.has(leaf));
  return named.length > 0 && named.every((leaf) => leaf === "boolean");
}

const MEMBERS = new Set(["property_signature", "method_signature"]);

function members(_: Reading, body: Node): Props {
  const props: Props = new Map();
  for (const member of code(body).filter((node) => MEMBERS.has(node.type))) {
    const name = field(member, "name")?.text;
    if (name) add(props, name, member.type === "property_signature" && isBoolean(member));
  }
  return props;
}

function declared(reading: Reading, declaration: Node): Props {
  if (reading.seen.has(declaration.id)) return new Map();
  reading.seen.add(declaration.id);
  reading.types.push(declaration.text);
  if (declaration.type === "type_alias_declaration") return resolve(reading, field(declaration, "value")!);
  const extended = code(declaration).filter((node) => node.type === "extends_type_clause");
  return together(reading, [...extended.flatMap(code), field(declaration, "body")!]);
}

function byName(reading: Reading, name: string): Props {
  const found = reading.declarations.get(name);
  if (!found) {
    reading.complete = false;
    return new Map();
  }
  return found.reduce<Props>((props, node) => merged(props, declared(reading, node)), new Map());
}

const keys = (type: Node): string[] =>
  type.descendantsOfType(["string"]).flatMap((key) => (key ? [key.text.slice(1, -1)] : []));

type Utility = (reading: Reading, args: Node[]) => Props;

const same: Utility = (reading, args) => together(reading, args.slice(0, 1));

const UTILITIES: Record<string, Utility> = {
  Readonly: same,
  Partial: same,
  Required: same,
  PropsWithChildren: (reading, args) => merged(same(reading, args), new Map([["children", false]])),
  Omit: (reading, args) => {
    const props = same(reading, args);
    for (const key of args[1] ? keys(args[1]) : []) props.delete(key);
    return props;
  },
  Pick: (reading, args) => {
    const props = same(reading, args);
    return new Map((args[1] ? keys(args[1]) : []).map((key) => [key, props.get(key) ?? false]));
  },
};

function generic(reading: Reading, node: Node): Props {
  const name = field(node, "name")!.text.replace(/^React\./, "");
  const args = field(node, "type_arguments");
  const utility = Object.hasOwn(UTILITIES, name) ? UTILITIES[name] : undefined;
  return utility ? utility(reading, args ? code(args) : []) : byName(reading, name);
}

const each = (reading: Reading, node: Node): Props => together(reading, code(node));

const RESOLVERS: Record<string, (reading: Reading, node: Node) => Props> = {
  object_type: members,
  interface_body: members,
  type_identifier: (reading, node) => byName(reading, node.text),
  generic_type: generic,
  intersection_type: each,
  union_type: each,
  parenthesized_type: each,
};

function resolve(reading: Reading, type: Node): Props {
  const resolver = RESOLVERS[type.type];
  if (resolver) return resolver(reading, type);
  reading.complete = false;
  return new Map();
}

/** Which type argument of a wrapper is the props. */
const WRAPPER_PROPS: Record<string, number> = { forwardRef: 1, memo: 0 };
const COMPONENT_TYPE = /^(React\.)?(FC|VFC|FunctionComponent)$/;

const typeArgument = (node: Node | null, index: number): Node | undefined => {
  const args = node && field(node, "type_arguments");
  return args ? code(args)[index] : undefined;
};

/** `forwardRef<R, P>(..)`, `memo<P>(..)` or `const A: FC<P> = ..` around the function. */
function propsTypeAround(node: Node): Node | undefined {
  const wrapped = outermost(node);
  for (let up = node.parent; up && up.id !== wrapped.parent?.id; up = up.parent) {
    const callee = field(up, "function")?.text.replace(/^React\./, "") ?? "";
    const type = Object.hasOwn(WRAPPER_PROPS, callee) ? typeArgument(up, WRAPPER_PROPS[callee]!) : undefined;
    if (type) return type;
  }
  const annotation = wrapped.parent && field(wrapped.parent, "type");
  const declaredAs = annotation && code(annotation)[0];
  if (declaredAs?.type !== "generic_type") return undefined;
  return COMPONENT_TYPE.test(field(declaredAs, "name")!.text) ? typeArgument(declaredAs, 0) : undefined;
}

function firstParameter(node: Node): Node | undefined {
  const list = field(node, "parameters");
  return list ? code(list)[0] : undefined;
}

function propsType(node: Node, parameter: Node | undefined): Node | undefined {
  const annotation = parameter && field(parameter, "type");
  return annotation ? code(annotation)[0] : propsTypeAround(node);
}

/** The prop one entry of `{ a, b = 1, c: d, ...rest }` takes. `rest` is not one. */
function destructured(entry: Node): string | undefined {
  if (entry.type === "shorthand_property_identifier_pattern") return entry.text;
  if (entry.type === "pair_pattern") return field(entry, "key")?.text;
  if (entry.type === "object_assignment_pattern") return field(entry, "left")?.text;
  return undefined;
}

function takenApart(parameter: Node | undefined): Props {
  const pattern = parameter && field(parameter, "pattern");
  if (pattern?.type !== "object_pattern") return new Map();
  return new Map(code(pattern).flatMap((entry) => destructured(entry) ?? []).map((name) => [name, false]));
}

/** The props, and the source of the declarations that say what they are. */
export function propsOf(node: Node, declarations: Declarations): { props: Props; types: string } {
  const reading: Reading = { declarations, seen: new Set(), types: [], complete: true };
  const parameter = firstParameter(node);
  const type = propsType(node, parameter);
  const props = type ? resolve(reading, type) : new Map<string, boolean>();
  const known = type && reading.complete;
  if (!known) merged(props, takenApart(parameter));
  return { props, types: [type?.text ?? "", ...reading.types].join("\n") };
}
