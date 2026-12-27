/**
 * A piece of the text and where it stands, in UTF-16 units. `glued`: nothing, not even a space, parts it from the one
 * before. `capital`: written with a capital first letter, which folding takes away.
 */
export type Token = { kind: Kind; text: string; from: number; to: number; glued: boolean; capital: boolean }
type Kind = 'word' | 'number' | 'date' | 'sign' | 'opaque'

const OPAQUE = '\ufffc'
/** Code, links and quotes: nothing in them is a plan of the writer. Code still being typed has no end yet. */
const NOT_PROSE = /```[\s\S]*?(?:```|$(?![\s\S]))|`[^`\n]*(?:`|$)|(?:https?:\/\/|www\.)\S+|\]\([^)\n]*\)|"[^"\n]*"|“[^”\n]*”|«[^»\n]*»|‘[^’\n]*’|(?<![\p{L}\p{N}])'[^'\n]*'(?![\p{L}\p{N}])|^>.*$/gmu
const PIECE = /(?<opaque>\ufffc+)|(?<date>[0-9]{4}-[0-9]{2}-[0-9]{2})|(?<number>[0-9]+(?:[.,:][0-9]+)*)|(?<word>\p{L}[\p{L}\p{M}]*)|(?<sign>[^\s])/gu

/** Lower case and no accents: "Miércoles" and "miercoles" are one word. */
export const fold = (text: string) => text.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '')

/** The pieces of each line: no due date runs over the end of one. */
export function linesOf(text: string): Token[][] {
  let start = 0
  return text
    .replace(NOT_PROSE, (s) => s.replace(/[^\n]/g, OPAQUE))
    .split('\n')
    .map((line) => {
      const tokens = piecesOf(line, start)
      start += line.length + 1
      return tokens
    })
}

function piecesOf(line: string, start: number): Token[] {
  let end = -1
  return Array.from(line.matchAll(PIECE), (m) => {
    const [kind, raw] = Object.entries(m.groups!).find(([, v]) => v !== undefined) as [Kind, string]
    const from = start + m.index
    const token = { kind, text: kind === 'word' ? fold(raw) : raw, from, to: from + raw.length, glued: from === end, capital: /^\p{Lu}/u.test(raw) }
    end = token.to
    return token
  })
}

/** The word at `i`, when it stands on its own. */
export const wordAt = (tokens: Token[], i: number): string | undefined => {
  const t = tokens[i]
  return t?.kind === 'word' && !(t.glued && joins(tokens[i - 1]!)) ? t.text : undefined
}
const joins = (t: Token) => t.kind === 'word' || t.kind === 'number'

/** What is written right after the piece before `i`, as the "th" of "5th". */
export const suffixAt = (tokens: Token[], i: number): string | undefined => {
  const t = tokens[i]
  return t?.kind === 'word' && t.glued ? t.text : undefined
}

export const signAt = (tokens: Token[], i: number, sign: string) => tokens[i]?.kind === 'sign' && tokens[i]!.text === sign

/** A whole number of one to three digits. */
export const numberAt = (tokens: Token[], i: number): number | undefined => {
  const t = tokens[i]
  return t?.kind === 'number' && /^\d{1,3}$/.test(t.text) ? Number(t.text) : undefined
}

/** Phrases by their words, the longest first: "due by" before "due". */
export type Phrases<T> = { words: string[]; means: T }[]
export const phrases = <T>(table: [T, string][]): Phrases<T> =>
  table.flatMap(([means, said]) => said.split('|').map((p) => ({ words: p.trim().split(' '), means }))).sort((a, b) => b.words.length - a.words.length)

/** The longest phrase that starts at `i`, and the piece after it. */
export function phraseAt<T>(tokens: Token[], i: number, table: Phrases<T>): { means: T; end: number } | undefined {
  if (wordAt(tokens, i) === undefined) return undefined
  const found = table.find((p) => p.words.every((w, k) => wordAt(tokens, i + k) === w))
  return found && { means: found.means, end: i + found.words.length }
}

/** Signs that make one name of what they touch: a path, an address, a tag, a file, a call. */
const JOINS_BEFORE = new Set([...'_/@#.\'’-=<$&`"“«\\'])
const JOINS_AFTER = new Set([...'_/@\'’-=>(%`"'])

export function startsClean(tokens: Token[], i: number): boolean {
  if (!tokens[i]!.glued) return true
  const before = tokens[i - 1]!
  return before.kind === 'sign' && !JOINS_BEFORE.has(before.text)
}

export function endsClean(tokens: Token[], end: number): boolean {
  const after = tokens[end]
  if (!after?.glued) return true
  if (after.kind !== 'sign') return false
  if (JOINS_AFTER.has(after.text)) return false
  // "friday.ts" is a file; "friday." ends a sentence.
  const next = tokens[end + 1]
  return !(after.text === '.' && next?.glued && next.kind !== 'sign')
}
