import assert from "node:assert/strict";
import { test } from "node:test";
import { measure } from "./measure.ts";

const only = (source: string, name = "A", file = "a.tsx") => {
  const found = measure(file, source).functions.find((fn) => fn.name === name);
  assert.ok(found, `no function ${name}`);
  return found;
};

const shape = (source: string) => only(source).metrics;

const props = (source: string) => {
  const { "interface-width": width, "boolean-props": booleans } = shape(source);
  return [width, booleans];
};

test("jsx depth counts elements, through callbacks, and not fragments", () => {
  const source = "function A() { return <><div><ul>{x.map((i) => <li key={i}><b /></li>)}</ul></div></> }";
  assert.equal(shape(source)["jsx-depth"], 4);
});

test("an inline props type", () => {
  const source = "function A({ a }: { a: string; b?: boolean; c: boolean | undefined; d(): void }) { return <p /> }";
  assert.deepEqual(props(source), [4, 2]);
});

test("an interface and what it extends", () => {
  const source =
    "interface Base { id: string; open: boolean }\ninterface P extends Base { x(): void; y: number }\nfunction A(props: P) { return <p /> }";
  assert.deepEqual(props(source), [4, 1]);
});

test("an alias of an intersection and a union", () => {
  const source = "type B = { a: string } & ({ b: boolean } | { c: string })\nfunction A(props: B) { return <p /> }";
  assert.deepEqual(props(source), [3, 1]);
});

test("Omit, Pick and PropsWithChildren", () => {
  const source = [
    "type P = { a: string; b: string; c: string }",
    "function A(p: Omit<P, 'a' | 'b'> & Pick<P, 'a'> & PropsWithChildren<{ d: string }>) { return <p /> }",
  ].join("\n");
  assert.deepEqual(props(source), [4, 0]);
});

test("a type from another file falls back to the destructured names", () => {
  assert.deepEqual(props("function A({ a, b = 1, c: d, ...rest }: Imported) { return <p /> }"), [3, 0]);
});

test("what is declared here and what is destructured add up", () => {
  const source = "interface P extends Imported { a: string }\nfunction A({ a, z }: P) { return <p /> }";
  assert.deepEqual(props(source), [2, 0]);
});

test("a type that refers to itself ends", () => {
  assert.deepEqual(props("interface P extends P { a: string }\nfunction A(p: P) { return <p /> }"), [1, 0]);
});

test("props given to React.FC", () => {
  assert.deepEqual(props("const A: React.FC<{ a: boolean }> = () => <p />"), [1, 1]);
});

test("props given to forwardRef or memo", () => {
  const forwarded = "const A = forwardRef<HTMLDivElement, { a: string; b: string }>(function A(p, ref) { return <div ref={ref} /> })";
  assert.deepEqual(props(forwarded), [2, 0]);
  assert.deepEqual(props("const A = memo<{ a: string }>((p) => <p />)"), [1, 0]);
});

test("state density counts state, effects and refs", () => {
  const source = [
    "function A() {",
    "  const [a, set] = useState(0); const r = React.useRef(null); useReducer(f, 1)",
    "  useEffect(() => {}, []); useLayoutEffect(() => {}); useMemo(() => 1, [])",
    "  return <p />",
    "}",
  ].join("\n");
  assert.equal(shape(source)["state-density"], 5);
});

test("branch weight is the depth of one side of a ternary", () => {
  const source = "function A({ x }) { return <div>{x ? <ul><li><b /></li></ul> : <p />}</div> }";
  const metrics = shape(source);
  assert.equal(metrics["branch-weight"], 3);
  assert.equal(metrics["jsx-depth"], 4);
});

test("only a capitalised function with JSX is a component", () => {
  const onlyCognitive = ["cognitive"];
  assert.deepEqual(Object.keys(only("function a() { return <p /> }", "a").metrics), onlyCognitive);
  assert.deepEqual(Object.keys(only("function A() { return 1 }").metrics), onlyCognitive);
  assert.deepEqual(Object.keys(only("function A() { return 1 }", "A", "a.ts").metrics), onlyCognitive);
});

test("an edited props type changes the component, another type does not", () => {
  const component = "function A(p: P) { return <p /> }";
  const before = only(`interface P { a: string }\n${component}`).fingerprint;
  assert.notEqual(only(`interface P { a: number }\n${component}`).fingerprint, before);
  assert.equal(only(`interface P { a: string }\ninterface Q { b: string }\n${component}`).fingerprint, before);
});
