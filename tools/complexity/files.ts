// Which files are measured: source that someone here wrote and that ships.
import type { Node } from "web-tree-sitter";
import { extensionOf, isMeasurable } from "./measure.ts";
import { parse } from "./parse.ts";
import { isTestOnly } from "./rust.ts";

const EXCLUDED_FOLDERS = new Set(["tests", "test", "__tests__", "androidTest", "node_modules", "dist", "target"]);
const EXCLUDED_ROOTS = new Set(["prototype", "bend"]);
// Tests, type declarations and configuration.
const EXCLUDED_NAMES = [/\.(test|spec)\./, /\.d\.(ts|mts)$/, /\.config\./, /^testSetup\./];

export function isSource(path: string): boolean {
  const folders = path.split("/");
  const name = folders.pop()!;
  if (EXCLUDED_ROOTS.has(folders[0] ?? "") || folders.some((folder) => EXCLUDED_FOLDERS.has(folder))) return false;
  return isMeasurable(name) && !EXCLUDED_NAMES.some((pattern) => pattern.test(name));
}

const HEADER_LINES = 5;
/** The comments a file starts with. */
const HEADER = /^(?:\s*(?:\/\/[^\n]*|\/\*[\s\S]*?\*\/))*/;

/** Says so in the comment it starts with. */
export function isGenerated(source: string): boolean {
  const header = HEADER.exec(source)![0].split("\n", HEADER_LINES).join("\n").toLowerCase();
  return header.includes("@generated") || (header.includes("generated") && header.includes("do not edit"));
}

/** A file's content on one side of the comparison, or null. */
export type Read = (path: string) => string | null;

const join = (folder: string, name: string): string => (folder ? `${folder}/${name}` : name);
const folderOf = (path: string): string => path.slice(0, Math.max(0, path.lastIndexOf("/")));
const nameOf = (path: string): string => path.slice(path.lastIndexOf("/") + 1, path.lastIndexOf("."));

/** The files that can declare the module in `path`, and the name they give it. */
function declarers(path: string): { name: string; parents: string[] } {
  const isFolderModule = nameOf(path) === "mod";
  const name = isFolderModule ? nameOf(`${folderOf(path)}.rs`) : nameOf(path);
  const folder = isFolderModule ? folderOf(folderOf(path)) : folderOf(path);
  const inside = ["mod.rs", "lib.rs", "main.rs"].map((file) => join(folder, file));
  return { name, parents: [...(folder ? [`${folder}.rs`] : []), ...inside].filter((parent) => parent !== path) };
}

function declaration(source: string, name: string): boolean | null {
  const tree = parse("rs", source);
  const found = tree.rootNode.descendantsOfType("mod_item").find((node: Node | null) => {
    return node && !node.childForFieldName("body") && node.childForFieldName("name")?.text === name;
  });
  const testOnly = found ? isTestOnly(found) : null;
  tree.delete();
  return testOnly;
}

/** A Rust module in its own file that only tests build: `#[cfg(test)] mod name;` somewhere above it. */
export function isTestModule(path: string, read: Read): boolean {
  if (extensionOf(path) !== "rs") return false;
  const { name, parents } = declarers(path);
  for (const parent of parents) {
    const source = read(parent);
    const testOnly = source === null ? null : declaration(source, name);
    if (testOnly !== null) return testOnly || isTestModule(parent, read);
  }
  return false;
}
