import assert from "node:assert/strict";
import { test } from "node:test";
import { compare } from "./compare.ts";
import { measure } from "./measure.ts";

/** A Rust function whose cognitive complexity is `ifs`. */
const fn = (name: string, ifs: number) => `fn ${name}() {\n${"    if a {}\n".repeat(ifs)}}`;

const rust = (...parts: string[]) => measure("a.rs", parts.join("\n")).functions;

const found = (before: string[], after: string[]) =>
  compare(rust(...before), rust(...after)).findings.map((f) => [f.kind, f.name, f.value, f.before]);

test("what the change did not touch is not reported", () => {
  assert.deepEqual(found([fn("f", 20)], [fn("f", 20), fn("g", 1)]), []);
});

test("a new function over the limit fails", () => {
  assert.deepEqual(found([], [fn("f", 16)]), [["new-over-limit", "f", 16, null]]);
  assert.deepEqual(found([], [fn("f", 15)]), []);
});

test("a function that got worse over the limit fails, from under it too", () => {
  assert.deepEqual(found([fn("f", 20)], [fn("f", 21)]), [["got-worse", "f", 21, 20]]);
  assert.deepEqual(found([fn("f", 3)], [fn("f", 16)]), [["got-worse", "f", 16, 3]]);
});

test("a touched function that was over and is not worse passes", () => {
  const edited = fn("f", 20).replace("if a", "if b");
  assert.deepEqual(found([fn("f", 20)], [edited]), [["was-over", "f", 20, 20]]);
});

test("what got simpler is counted, over the limit still or not", () => {
  const simpler = (after: number) =>
    compare(rust(fn("f", 20)), rust(fn("f", after))).simpler.map((s) => [s.name, s.value, s.before]);
  assert.deepEqual(simpler(18), [["f", 18, 20]]);
  assert.deepEqual(simpler(2), [["f", 2, 20]]);
  assert.deepEqual(simpler(20), []);
});

test("a renamed function is new", () => {
  assert.deepEqual(found([fn("f", 20)], [fn("g", 20)]), [["new-over-limit", "g", 20, null]]);
});

test("moved in the file with the same source is the same function", () => {
  const [a, b] = [fn("a", 20), fn("b", 1)];
  assert.deepEqual(found([a, b], [b, a]), []);
  const moved = `mod m {\n    ${a.replaceAll("\n", "\n    ")}\n}`;
  assert.deepEqual(found([a], [moved]), []);
});

test("moved and edited into another scope is new", () => {
  const moved = `mod m {\n${fn("a", 21)}\n}`;
  assert.deepEqual(found([fn("a", 20)], [moved]), [["new-over-limit", "m > a", 21, null]]);
});

test("a function without a name pairs only identical source", () => {
  const unnamed = (ifs: number) => measure("a.js", `[() => {\n${"  if (a) {}\n".repeat(ifs)}}];`).functions;
  assert.deepEqual(unnamed(1).map((f) => f.name), ["<anonymous>"]);
  assert.deepEqual(compare(unnamed(20), unnamed(20)).findings, []);
  assert.deepEqual(compare(unnamed(20), unnamed(18)).findings.map((f) => [f.kind, f.before]), [["new-over-limit", null]]);
});

test("a name used twice pairs only identical source", () => {
  const before = [fn("f", 17), fn("f", 18)];
  assert.deepEqual(found(before, before), []);
  assert.deepEqual(found(before, [fn("f", 16), fn("f", 18)]), [["new-over-limit", "f", 16, null]]);
});

test("one function before pairs with one after", () => {
  assert.deepEqual(found([fn("f", 20)], [fn("f", 20), fn("f", 20)]), [["new-over-limit", "f", 20, null]]);
});

const component = (count: number) => {
  const names = Array.from({ length: count }, (_, i) => `p${i}: string`);
  return measure("a.tsx", `interface P { ${names.join("; ")} }\nfunction A(p: P) { return <p /> }`).functions;
};

test("an edited props type touches its component", () => {
  const [finding] = compare(component(10), component(11)).findings;
  assert.deepEqual([finding?.kind, finding?.metric, finding?.value, finding?.limit], ["got-worse", "interface-width", 11, 10]);
});

test("a function that becomes a component over a limit is new to that limit", () => {
  const plain = measure("a.tsx", "function A() { return null }").functions;
  const deep = measure("a.tsx", `function A() { return ${"<div>".repeat(10)}${"</div>".repeat(10)} }`).functions;
  assert.deepEqual(compare(plain, deep).findings.map((f) => [f.kind, f.metric, f.before]), [["new-over-limit", "jsx-depth", null]]);
});
