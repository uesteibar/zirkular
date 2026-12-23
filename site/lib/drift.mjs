// The drift check: the mock app (site/src/app) draws the real app's markup with the real app's stylesheet.
// Every class the mock writes must be defined there; its own classes start with "zk-" and are exempt.
//
// Most classes are built from pieces ('av' + size, cond ? ' on' : '', a helper's argument), so the sources
// are parsed and each class expression is followed to the strings it can take. The parser is rolldown's,
// already in web/node_modules as Vite's: no dependency of the site's own. A class that cannot be followed
// stops the check instead of passing unseen.
import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';

export const OWN_PREFIX = 'zk-';
// Names the real web app writes without any rule of their own (web/src: hooks, and values such as a
// block's type). The mock copies the app's markup, so it writes them too. Only a name that had no rule
// to lose belongs here.
export const UNSTYLED_IN_APP = [
  'changed', 'choice', 'draft', 'email', 'filled', 'nb-inbox', 'pu-said', 'rq-block', 'rq-d-head',
  'rq-d-inner', 'rq-row-a', 'rq-row-d', 'side-sec-label', 'variants',
];
// The mock's own cursor modifiers, styled in mock.css, from before the "zk-" convention.
export const MOCK_MODIFIERS = ['ag', 'down', 'hu', 'left'];
const UNKNOWN = '\u0000';
const MAX_VALUES = 512;

async function parser(webDir) {
  let path;
  try {
    path = createRequire(new URL('package.json', webDir)).resolve('rolldown/parseAst');
  } catch {
    throw new Error('the drift check needs the web app\'s dependencies: run `npm ci` in web/');
  }
  return (await import(pathToFileURL(path))).parseAst;
}

function children(node) {
  return Object.values(node).flat().filter((v) => v && typeof v.type === 'string');
}

const isFunction = (n) => /Function(Declaration|Expression)$/.test(n.type);

// Scopes are per function (blocks are folded into them: more strings, never fewer).
function analyse(ast) {
  const scopeOf = new Map();
  const uses = [];
  const newScope = (parent, fn) => ({ parent, fn, names: new Map() });
  const declare = (scope, name, extra = {}) => {
    if (!scope.names.has(name)) scope.names.set(name, { values: [], calls: [], fns: [], ...extra });
    return Object.assign(scope.names.get(name), extra);
  };
  const lookup = (scope, name) => {
    for (let s = scope; s; s = s.parent) if (s.names.has(name)) return s.names.get(name);
    return null;
  };

  (function collect(node, scope) {
    if (node.type === 'FunctionDeclaration') declare(scope, node.id.name).fns.push(node);
    if (isFunction(node)) {
      scope = newScope(scope, node);
      node.params.forEach((p, index) => { if (p.name) declare(scope, p.name, { param: { fn: node, index } }); });
    }
    if (node.type === 'VariableDeclarator' && node.id.name) {
      const binding = declare(scope, node.id.name);
      if (node.init) {
        binding.values.push(node.init);
        if (isFunction(node.init)) binding.fns.push(node.init);
      }
    }
    scopeOf.set(node, scope);
    children(node).forEach((c) => collect(c, scope));
  })(ast, newScope(null, null));

  const callsOf = new Map();
  for (const [node, scope] of scopeOf) {
    if (node.type === 'AssignmentExpression' && node.left.type === 'Identifier') {
      lookup(scope, node.left.name)?.values.push(node.right);
    }
    if (node.type === 'CallExpression' && node.callee.type === 'Identifier') {
      for (const fn of lookup(scope, node.callee.name)?.fns ?? []) {
        if (!callsOf.has(fn)) callsOf.set(fn, []);
        callsOf.get(fn).push(node);
      }
    }
    uses.push(node);
  }
  return { nodes: uses, scopeOf, lookup, callsOf };
}

const cross = (a, b) => {
  const out = new Set();
  for (const x of a) for (const y of b) out.add(x + y);
  return out.size > MAX_VALUES ? new Set([UNKNOWN]) : out;
};

// The strings an expression can be.
function valuesOf(node, model, seen = new Set()) {
  const go = (n) => valuesOf(n, model, seen);
  const union = (...sets) => new Set(sets.flatMap((s) => [...s]));
  switch (node?.type) {
    case undefined: return new Set(['']);
    case 'Literal': return new Set([node.value == null ? '' : String(node.value)]);
    case 'TemplateLiteral':
      return node.quasis.reduce((acc, q, i) => cross(cross(acc, [q.value.cooked]), i < node.expressions.length ? go(node.expressions[i]) : ['']), new Set(['']));
    case 'ParenthesizedExpression': return go(node.expression);
    case 'ConditionalExpression': return union(go(node.consequent), go(node.alternate));
    case 'LogicalExpression': return union(node.operator === '&&' ? [''] : go(node.left), go(node.right));
    case 'BinaryExpression': return node.operator === '+' ? cross(go(node.left), go(node.right)) : new Set([UNKNOWN]);
    case 'Identifier': {
      const binding = model.lookup(model.scopeOf.get(node), node.name);
      if (!binding) return new Set([UNKNOWN]);
      if (seen.has(binding)) return new Set(['']);
      seen.add(binding);
      let sources = binding.values;
      if (binding.param) {
        const calls = model.callsOf.get(binding.param.fn);
        sources = calls ? [...calls.map((c) => c.arguments[binding.param.index]), ...binding.values] : [];
      }
      const out = sources.length ? union(...sources.map(go)) : new Set([UNKNOWN]);
      seen.delete(binding);
      return out;
    }
    default: return new Set([UNKNOWN]);
  }
}

// 'a' + b + 'c' -> ['a', b, 'c']
function parts(node) {
  if (node.type === 'ParenthesizedExpression') return parts(node.expression);
  if (node.type === 'BinaryExpression' && node.operator === '+') return [...parts(node.left), ...parts(node.right)];
  if (node.type === 'TemplateLiteral') {
    return node.quasis.flatMap((q, i) => [{ type: 'Literal', value: q.value.cooked }, ...(node.expressions[i] ? [node.expressions[i]] : [])]);
  }
  return [node];
}

// Every value written into a class="…" of the HTML one concatenation builds.
function classAttributes(chain, model, found) {
  const list = parts(chain);
  list.forEach((part, i) => {
    if (part.type !== 'Literal' || typeof part.value !== 'string') return;
    for (const match of part.value.matchAll(/class="/g)) {
      let open = new Set([part.value.slice(match.index + match[0].length)]);
      let j = i + 1;
      for (;;) {
        for (const v of open) {
          const end = v.indexOf('"');
          if (end >= 0) { found(v.slice(0, end), chain); open.delete(v); }
        }
        if (!open.size) break;
        if (j >= list.length) { open.forEach((v) => found(v, chain)); break; }
        open = cross(open, valuesOf(list[j++], model));
      }
    }
  });
}

function written(source, parseAst) {
  const model = analyse(parseAst(source, { preserveParens: false }));
  const classes = new Map();
  const unfollowed = [];
  const line = (node) => source.slice(0, node.start).split('\n').length;
  const found = (text, node) => {
    for (const token of text.split(/\s+/).filter(Boolean)) {
      if (token.includes(UNKNOWN)) unfollowed.push(line(node));
      else if (!classes.has(token)) classes.set(token, line(node));
    }
  };
  const all = (expr, node) => valuesOf(expr, model).forEach((v) => found(v, node));
  const inChain = new Set();

  for (const node of model.nodes) {
    if (!inChain.has(node) && (node.type === 'TemplateLiteral' || (node.type === 'Literal' && typeof node.value === 'string') || (node.type === 'BinaryExpression' && node.operator === '+'))) {
      parts(node).forEach((p) => inChain.add(p));
      (function mark(n) { if (n.type === 'BinaryExpression' && n.operator === '+') { inChain.add(n.left); inChain.add(n.right); mark(n.left); mark(n.right); } })(node);
      classAttributes(node, model, found);
    }
    if (node.type === 'CallExpression' && node.callee.type === 'MemberExpression') {
      const { object, property } = node.callee;
      if (object.type === 'MemberExpression' && object.property.name === 'classList' && ['add', 'toggle'].includes(property.name)) {
        (property.name === 'add' ? node.arguments : node.arguments.slice(0, 1)).forEach((a) => all(a, node));
      }
      if (property.name === 'setAttribute' && node.arguments[0]?.value === 'class') all(node.arguments[1], node);
    }
    if (node.type === 'AssignmentExpression' && node.left.type === 'MemberExpression' && node.left.property.name === 'className') all(node.right, node);
  }
  return { classes, unfollowed };
}

export function definedClasses(css) {
  const bare = css.replace(/\/\*[\s\S]*?\*\/|"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'|url\([^)]*\)/g, ' ');
  return new Set(Array.from(bare.matchAll(/\.(-?[A-Za-z_][\w-]*)/g), (m) => m[1]));
}

// sources: { fileName: javascript }. Returns { missing: [class], where: { class: 'file:line' }, checked: n }.
export async function checkDrift({ sources, css, webDir }) {
  const parseAst = await parser(webDir);
  const defined = definedClasses(css);
  const where = {};
  for (const [file, source] of Object.entries(sources)) {
    const { classes, unfollowed } = written(source, parseAst);
    if (unfollowed.length) {
      throw new Error(`${file}:${unfollowed[0]}: a class comes from a value the drift check cannot follow (lines ${[...new Set(unfollowed)].join(', ')})`);
    }
    for (const [name, line] of classes) if (!name.startsWith(OWN_PREFIX)) where[name] ??= `${file}:${line}`;
  }
  const exempt = new Set([...UNSTYLED_IN_APP, ...MOCK_MODIFIERS]);
  const missing = Object.keys(where).filter((name) => !defined.has(name) && !exempt.has(name)).sort();
  return { missing, where, checked: Object.keys(where).length };
}
