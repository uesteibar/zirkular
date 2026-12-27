// One parser for every language: tree-sitter grammars compiled to WebAssembly.
import { createRequire } from "node:module";
import { Language, Parser, type Node, type Tree } from "web-tree-sitter";

const packaged = createRequire(import.meta.url);

await Parser.init();

async function parser(wasm: string): Promise<Parser> {
  const made = new Parser();
  made.setLanguage(await Language.load(packaged.resolve(wasm)));
  return made;
}

const RUST = await parser("tree-sitter-rust/tree-sitter-rust.wasm");
const TS = await parser("tree-sitter-typescript/tree-sitter-typescript.wasm");
const TSX = await parser("tree-sitter-typescript/tree-sitter-tsx.wasm");
const KOTLIN = await parser("@tree-sitter-grammars/tree-sitter-kotlin/tree-sitter-kotlin.wasm");

const PARSERS: Record<string, Parser> = { rs: RUST, ts: TS, tsx: TSX, js: TSX, jsx: TSX, mjs: TSX, kt: KOTLIN };

// Kotlin lets these words be names, but the grammar reads them as modifiers and gives up. A modifier is
// always followed by another word or an annotation, so anywhere else the word is a name.
const KOTLIN_SOFT_NAME =
  /(?<![$\p{L}\p{N}_`])(?:actual|annotation|by|companion|data|enum|expect|external|final|infix|inline|inner|lateinit|open|operator|sealed|value)(?![\p{L}\p{N}_`])(?![ \t\r\n]*[\p{L}_@`])/gu;

// The first letter becomes its full-width twin: still a name, and as long, so every position in the tree
// is a position in the source.
const WIDE = 0xfee0;
const widened = (word: string): string => String.fromCharCode(word.charCodeAt(0) + WIDE) + word.slice(1);

/** A name read from a tree, as it is written in the source. */
export const asWritten = (name: string): string =>
  name.replace(/[\uff41-\uff5a]/g, (letter) => String.fromCharCode(letter.charCodeAt(0) - WIDE));

function read(extension: string, source: string): Tree {
  const tree = PARSERS[extension]?.parse(source);
  if (!tree) throw new Error(`no grammar for .${extension} files`);
  return tree;
}

/** The Kotlin grammar also gives up on `class A { val x = 1 }`: it wants a `;` before that brace. */
function parseKotlin(source: string): Tree {
  const named = source.replace(KOTLIN_SOFT_NAME, widened);
  const tree = read("kt", named);
  if (!tree.rootNode.hasError) return tree;
  const closed = read("kt", named.replace(/ }/g, ";}"));
  const [kept, dropped] = closed.rootNode.hasError ? [tree, closed] : [closed, tree];
  dropped.delete();
  return kept;
}

export const parse = (extension: string, source: string): Tree =>
  extension === "kt" ? parseKotlin(source) : read(extension, source);

/** The line of the first thing the grammar could not read, or null. */
export function firstError(node: Node): number | null {
  if (!node.hasError) return null;
  if (node.isError || node.isMissing) return node.startPosition.row + 1;
  for (const child of node.children) {
    const line = child && firstError(child);
    if (line) return line;
  }
  return node.startPosition.row + 1;
}
