// The scores and names of functions, per language, from small sources.
import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { measure } from "./measure.ts";

/** [what the row shows, source, the expected cognitive score of each function by name] */
type Row = [string, string, Record<string, number>];

function table(file: string, rows: Row[]): void {
  describe(file, () => {
    for (const [what, source, expected] of rows) {
      test(what, () => {
        const { functions, gap } = measure(file, source);
        assert.equal(gap, null, `does not parse: line ${gap}`);
        assert.deepEqual(Object.fromEntries(functions.map((f) => [f.name, f.cognitive])), expected);
      });
    }
  });
}

table("a.rs", [
  ["nothing to follow", "fn f() {}", { f: 0 }],
  ["if, else if, else", "fn f() { if a {} else if b {} else {} }", { f: 3 }],
  ["nesting adds up", "fn f() { for x in v { if x { while y {} } } }", { f: 6 }],
  ["match scores once, its arms nest", "fn f() { match x { 1 => if a {}, _ => {} } }", { f: 3 }],
  ["one per run of an operator", "fn f() { let z = a && b && c || d; }", { f: 2 }],
  ["parentheses do not split a run", "fn f() { let z = a && (b && c); }", { f: 1 }],
  ["a negation does", "fn f() { let z = a && !(b && c); }", { f: 2 }],
  ["a let chain is a run", "fn f() { if let Some(a) = x && a > 1 && b {} }", { f: 2 }],
  ["while let is a loop", "fn f() { while let Some(x) = it.next() {} }", { f: 1 }],
  ["guards score nothing", "fn f() { let Some(x) = y else { return; }; x.parse()?; x?.z; }", { f: 0 }],
  ["a closure nests", "fn f() { v.map(|x| if x > 0 { 1 } else { 2 }); }", { f: 3 }],
  ["a nested fn folds in", "fn f() { fn g(a: bool) { if a {} } }", { f: 2 }],
  ["a labelled jump", "fn f() { 'a: loop { break 'a; } }", { f: 2 }],
  ["a plain jump", "fn f() { loop { break; } }", { f: 1 }],
  ["recursion counts once", "fn f(n: u8) { f(n - 1); f(n - 2); }", { f: 1 }],
  ["a method calls itself", "impl S { fn go(&self) { self.go() } }", { "impl S > go": 1 }],
  ["Self:: is itself", "impl S { fn go() { Self::go() } }", { "impl S > go": 1 }],
  ["another type's new is not", "impl S { fn new() -> S { T::new() } }", { "impl S > new": 0 }],
  ["a free fn named like the method is not", "impl S { fn go(&self) { go() } }", { "impl S > go": 0 }],
  ["names carry their scope", "mod a { impl Display for S { fn fmt() {} } trait T { fn d() {} } }", {
    "a > impl Display for S > fmt": 0,
    "a > T > d": 0,
  }],
  ["test code is not measured", "#[cfg(test)]\nmod tests { fn t() {} }\n#[cfg(test)]\nfn h() {}\n#[test]\nfn u() {}\n#[tokio::test]\n// why\nasync fn v() {}\nfn real() {}", { real: 0 }],
  ["a test-only file is not measured", "#![cfg(test)]\nfn t() {}", {}],
  ["cfg(any(test, ..)) is real code", "#[cfg(any(test, unix))]\nfn f() {}", { f: 0 }],
  ["macro bodies are not read", "fn f() { select! { a = b => if a && c {} } }", { f: 0 }],
]);

table("a.ts", [
  ["if, else if, else", "function f() { if (a) {} else if (b) {} else {} }", { f: 3 }],
  ["else with a block holding an if nests", "function f() { if (a) {} else { if (b) {} } }", { f: 4 }],
  ["switch scores once, its cases nest", "function f() { switch (a) { case 1: if (b) {} break } }", { f: 3 }],
  ["catch scores and nests", "function f() { try { if (a) {} } catch { if (b) {} } finally {} }", { f: 4 }],
  ["a ternary in a ternary", "function f() { return a ? (b ? 1 : 2) : 3 }", { f: 3 }],
  ["every loop", "function f() { for (;;) {} for (const a of b) {} while (c) {} do {} while (d) }", { f: 4 }],
  ["?? is an operator", "function f() { return a ?? b ?? c }", { f: 1 }],
  ["runs of different operators", "function f() { return (a || b) ?? c }", { f: 2 }],
  ["optional chaining scores nothing", "function f() { return a?.b?.() }", { f: 0 }],
  ["a callback nests", "function f() { return xs.map((x) => (x ? 1 : 2)) }", { f: 2 }],
  ["a labelled jump", "function f() { outer: for (;;) { continue outer } }", { f: 2 }],
  ["recursion", "function f(n) { return f(n - 1) }", { f: 1 }],
  ["a method that calls itself", "class A { go() { this.go() } }", { "A > go": 1 }],
  ["an arrow that is one expression", "const f = (a) => (a ? 1 : 2)", { f: 1 }],
  ["names through wrappers", "export const X = memo(forwardRef(function (p, ref) { return null }))", { X: 0 }],
  ["classes and objects", "class A { m() {} }\nconst api = { get: () => 1, deep: { put() {} } }", {
    "A > m": 0,
    "api > get": 0,
    "api > deep > put": 0,
  }],
  ["a callback at the top is named by its call", "self.addEventListener('fetch', (e) => { if (e) {} })", {
    "self.addEventListener('fetch')": 1,
  }],
  ["a file in an IIFE is not one function", "(function () {\n  function a(x) { if (x) {} }\n  const b = () => 1\n})()", { a: 1, b: 0 }],
  ["also an arrow IIFE with a semicolon first", ";(() => { function a() {} })()", { a: 0 }],
  ["also an IIFE whose result is kept", "window.K = (function () { function a() {} return { a } })()\nconst L = (() => { function b() {} })()", { a: 0, b: 0 }],
  ["declarations without a body", "declare function f(): void\ninterface I { m(): void }", {}],
]);

table("a.tsx", [
  ["an element with children nests", "function f() { return <div>{a ? <b /> : null}</div> }", { f: 2 }],
  ["a fragment does not", "function f() { return <>{a ? <b /> : null}</> }", { f: 1 }],
  ["&& in JSX is one run", "function f() { return <div>{a && <span />}</div> }", { f: 1 }],
  ["attributes are not children", "function f() { return <div onClick={() => (a ? 1 : 2)}>x</div> }", { f: 2 }],
]);

table("a.js", [["plain JavaScript and JSX", "export function f() { return a ? <b /> : null }", { f: 1 }]]);
table("a.mjs", [["a module", "export default async function () { for (;;) {} }", { default: 1 }]]);

table("a.kt", [
  ["if, else if, else", "fun f() { if (a) {} else if (b) {} else {} }", { f: 3 }],
  ["if as a value", "fun f() = if (a) 1 else 2", { f: 2 }],
  ["when scores once, its entries nest", "fun f() { when (a) { 1 -> if (b) x()\n else -> y() } }", { f: 3 }],
  ["catch scores and nests", "fun f() { try { } catch (e: Exception) { if (a) {} } finally { } }", { f: 3 }],
  ["every loop", "fun f() { for (i in a) {} while (b) { do {} while (c) } }", { f: 4 }],
  ["elvis is an operator", "fun f() = a ?: b ?: c", { f: 1 }],
  ["runs of operators", "fun f() = a && b && c || d", { f: 2 }],
  ["safe calls score nothing", "fun f() = a?.b?.c()", { f: 0 }],
  ["a lambda nests", "fun f() { items.forEach { if (it) g() } }", { f: 2 }],
  ["a local fun folds in", "fun f() { fun g() { if (a) {} } }", { f: 2 }],
  ["a labelled jump", "fun f() { loop@ for (i in a) { break@loop } }", { f: 2 }],
  ["recursion", "fun f(n: Int) { f(n - 1) }", { f: 1 }],
  ["another object's f is not", "fun f() { other.f() }", { f: 0 }],
  ["names carry their scope", "class Store {\n  companion object { fun make() = 1 }\n  fun Modifier.glow() = this\n}\nobject O { fun bar() {} }", {
    "Store > Companion > make": 0,
    "Store > Modifier.glow": 0,
    "O > bar": 0,
  }],
  ["getters, constructors and init blocks", "class A {\n  val y: Int get() = if (a) 1 else 2\n  constructor(b: Int) : this() { if (b > 0) {} }\n  init { if (a) {} }\n}", {
    "A > y.get": 2,
    "A > constructor": 1,
    "A > init": 1,
  }],
  ["a lambda kept outside a function", "class A { private val go: (Int) -> Unit = { if (it > 0) g() } }", { "A > go": 1 }],
  ["a lambda that is a parameter's default", "class A(private val go: (Int) -> Unit = { if (it > 0) g() })", { "A > go": 1 }],
  ["a lambda after a call's arguments", "class A { val x = listOf(Item(\"a\") { if (b) c() }) }", { "A > x > Item()": 1 }],
  ["a lambda at the end of a chain", "class A { val y = flow.map(f).onEach { if (it) g() } }", { "A > y > .onEach()": 1 }],
  ["declarations without a body", "interface I { fun q() }", {}],
  ["open as a name parses", "fun f(xs: List<Int>) { xs.forEach { open -> if (open > 0) open(open) } }", { f: 2 }],
  ["inline, data and by as names parse", "fun inline(data: Int, by: Int) { inline(1, 2); if (by > 0) data.toString() }", { inline: 2 }],
  ["open as a modifier stays one", "open class A { open fun f() {} }", { "A > f": 0 }],
]);

test("lines, parameters, nesting and cyclomatic are reported", () => {
  const source = "fn f(a: u8, b: u8) {\n    if a > 0 && b > 0 {\n        for _ in 0..a {}\n    }\n}\n";
  const [f] = measure("a.rs", source).functions;
  assert.deepEqual([f.line, f.lines, f.params, f.nesting, f.cyclomatic], [1, 5, 2, 2, 4]);
});

test("a file that does not parse says where", () => {
  assert.equal(measure("a.ts", "function f() {}\nfunction g( {\n").gap, 2);
});

table("a.js", [
  ["a call on a chain is named by its last part", "load(a).then(() => { if (a) {} })", { ".then()": 1 }],
  ["so is a call on what a call returned", "$('b').on('x', () => {})", { ".on('x')": 0 }],
  ["a function called in place, inside a block", "{ (function () { if (a) {} })() }", { "<anonymous>": 1 }],
]);
