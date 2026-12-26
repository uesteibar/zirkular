/**
 * What the editor saves: the stored text wherever the person changed nothing, line by line, and the editor's own
 * spelling only for the lines that changed.
 */
import type { JSONContent } from '@tiptap/core'
import { CELL_NODE, HEADER_CELL_NODE } from './nodeNames'
import { readMarkdown, type ReadOptions } from './readMarkdown'
import { type Line, writeLines, writeMarkdown } from './writeMarkdown'

/**
 * A non-blank line and the empty lines before it. `depth` counts the lines it is nested under: the column the editor
 * writes it at also follows the width of the markers above, which changes when a list reaches ten.
 */
type Entry = Line & { gap: string[]; depth: number }
/** The same line as stored, with what stood between it and the line before. */
type Piece = { text: string; gap: string; lead: string }
type Unit = { key: string; lines: number[] }

const LINE_BREAKS = /(\r\n|\r|\n)/
/** Indentation and marker: what a changed line may keep of its stored spelling. */
const PREFIX = /^\s*(?:(?:[-*+]|\d+[.)])(?:\s+\[[ xX]\])?\s+|>\s?|#{1,4}\s+)?/
const INDENT = /^\s*/
const NUMBER = /\d+(?=[.)])/
/** A line of a numbered list, up to its number. */
const NUMBERED = /^(\s*)\d+(?=[.)])/
/** A list marker the reader knows: its bullet, or what closes its number. */
const MARKER = /^(\s*)(?:([-*])|\d+([.)]))(?=\s)/
const BOX = /\[[ xX]\]/

/** What the text says about a node; the editor's other attributes are its own. */
const SAID = ['level', 'start', 'language', 'open', 'checked', 'id', 'key', 'src', 'alt', 'align']
const ITEMS = new Set(['listItem', 'taskItem'])
const CELLS = new Set([HEADER_CELL_NODE, CELL_NODE])

/** What a table's row says of a cell: nothing of the spaces at its edges. */
function trimmed(content: JSONContent[]): JSONContent[] {
  const edge = (node: JSONContent | undefined, trim: (text: string) => string) =>
    node?.type === 'text' && !node.marks?.length ? { ...node, text: trim(node.text!) } : node
  const out = content.slice()
  if (out.length) out[0] = edge(out[0], (text) => text.trimStart())!
  if (out.length) out[out.length - 1] = edge(out[out.length - 1], (text) => text.trimEnd())!
  return out.filter((node) => node.text !== '')
}

/**
 * A document as far as its text can say it, to compare the one on screen with one that was read: no default
 * attributes and no empty paragraphs but an item's own. `loose` also forgets the spaces a line starts with, which the
 * reader does not draw.
 */
function shape(node: JSONContent, loose: boolean): unknown[] {
  const children: unknown[] = []
  let text = ''
  let marks = ''
  let lineStart = true
  const flush = () => {
    if (text) children.push([text, marks])
    text = ''
  }
  const content = CELLS.has(node.type!) ? trimmed(node.content ?? []) : node.content
  content?.forEach((child, k) => {
    if (child.type === 'paragraph' && !child.content?.length && !(k === 0 && ITEMS.has(node.type!))) return
    const own = JSON.stringify((child.marks ?? []).map((m) => [m.type, m.attrs?.href]).sort())
    if (child.type === 'text') {
      const value = loose && lineStart ? child.text!.trimStart() : child.text!
      if (!value) return
      if (own !== marks) flush()
      marks = own
      text += value
      lineStart = false
      return
    }
    flush()
    children.push([shape(child, loose), own])
    lineStart = child.type === 'hardBreak'
  })
  flush()
  return [node.type, SAID.map((name) => node.attrs?.[name] || null), children]
}

const indent = (line: string) => INDENT.exec(line)![0].length
/** The marker and no indentation, numbers and ticks ignored: two lines of the same kind. */
const kind = (line: string) => PREFIX.exec(line)![0].replace(NUMBER, '1').replace(BOX, '[]').replace(/\s+/g, ' ').trim()

/** Whether the numbered line at `k` is the one its list counts from: the only number that says anything. */
function counts(list: Entry[], k: number): boolean {
  // An empty line ends the list above.
  if (list[k]!.gap.length) return true
  const column = indent(list[k]!.text)
  let above = k - 1
  while (above >= 0 && indent(list[above]!.text) > column) above--
  const line = list[above]?.text
  return line === undefined || indent(line) < column || !NUMBERED.test(line)
}

/** What makes two lines the same one: the depth and every character, but for a number that nothing reads. */
const keyOf = (list: Entry[], k: number) => {
  const text = list[k]!.text.trimStart()
  return `${list[k]!.depth} ${counts(list, k) ? text : text.replace(NUMBERED, '#')}`
}

const wordsOf = (line: string) => line.slice(PREFIX.exec(line)![0].length)
const letterPairs = (words: string) => Array.from({ length: words.length + 1 }, (_, k) => ` ${words} `.slice(k, k + 2))

/** How alike two runs of words are, from 0 to 1: the share of pairs of letters they have in common. */
function likeness(a: string, b: string): number {
  const [from, to] = [letterPairs(a), letterPairs(b)]
  const left = new Map<string, number>()
  for (const pair of from) left.set(pair, (left.get(pair) ?? 0) + 1)
  let shared = 0
  for (const pair of to) {
    const n = left.get(pair)
    if (!n) continue
    left.set(pair, n - 1)
    shared++
  }
  return (2 * shared) / (from.length + to.length)
}

/** Of two halves of a split line, the one that starts as it did is the line the person had. */
const SAME_START = 0.75

function sharedStart(a: string, b: string): number {
  const length = Math.min(a.length, b.length)
  let k = 0
  while (k < length && a[k] === b[k]) k++
  return length ? k / length : 0
}

/** Lines of one kind may always stand for each other; of two kinds, only where most of the words are the same. */
function affinity(old: string, now: string): number {
  const [was, is] = [wordsOf(old), wordsOf(now)]
  const alike = likeness(was, is) + SAME_START * sharedStart(was, is)
  // Squared, so that one line that is plainly the same outweighs two that are only somewhat alike.
  if (kind(old) === kind(now)) return 0.1 + alike ** 2
  return Math.max(0, alike - 0.5)
}

/** Which of the lines that went each line that came replaces, as [old, new]: the most alike, in order. */
function replacements(old: string[], now: string[]): [number, number][] {
  const score = old.map((a) => now.map((b) => affinity(a, b)))
  const best = Array.from({ length: old.length + 1 }, () => new Array<number>(now.length + 1).fill(0))
  const paired = (i: number, j: number) => (score[i]![j]! ? score[i]![j]! + best[i + 1]![j + 1]! : 0)
  for (let i = old.length - 1; i >= 0; i--)
    for (let j = now.length - 1; j >= 0; j--) best[i]![j] = Math.max(paired(i, j), best[i + 1]![j]!, best[i]![j + 1]!)
  const pairs: [number, number][] = []
  let i = 0
  let j = 0
  while (i < old.length && j < now.length) {
    if (best[i]![j] === paired(i, j)) pairs.push([i++, j++])
    else if (best[i]![j] === best[i + 1]![j]) i++
    else j++
  }
  return pairs
}

/**
 * A changed line in the stored spelling of its marker: `before` and `now` are how the editor wrote it then and writes
 * it now, `moved` is `now` at the stored indentation, taken where the line is no longer `level` with where it was. A box
 * that was ticked or cleared takes the new tick, and a line the list now `counts` from takes the new number.
 */
function respell(there: string, before: string, now: string, moved: string, first: boolean, level: boolean): string {
  const [old, was, is] = [there, before, now].map((line) => PREFIX.exec(line)![0]) as [string, string, string]
  // Another kind of line altogether has nothing of its old spelling to keep.
  if (kind(was) !== kind(is)) return moved
  // A table's row has no marker, whatever its first stored cell starts with.
  let marker = kind(was) ? old : INDENT.exec(old)![0]
  const box = BOX.exec(is)?.[0]
  if (box && BOX.exec(was)?.[0] !== box) marker = marker.replace(BOX, box)
  const number = NUMBER.exec(is)?.[0]
  if (first && number && NUMBER.exec(was)?.[0] !== number) marker = marker.replace(NUMBER, number)
  return (level ? marker : INDENT.exec(moved)![0] + marker.trimStart()) + now.slice(is.length)
}

/** The stored line beside the new line at `n`, in its list and at its depth: searched above, then below. */
function neighbour(next: Entry[], n: number, placed: (m: number) => string | undefined): string | undefined {
  const column = indent(next[n]!.text)
  const numbered = NUMBERED.test(next[n]!.text)
  for (const step of [-1, 1]) {
    for (let m = n + step; m >= 0 && m < next.length; m += step) {
      const { text } = next[m]!
      if (indent(text) > column) continue
      if (indent(text) < column || !MARKER.test(text) || NUMBERED.test(text) !== numbered) break
      const there = placed(m)
      if (there !== undefined && MARKER.test(there)) return there
    }
  }
}

/** A new list line with the indentation and the bullet or delimiter of its stored neighbour. */
function borrow(there: string, now: string): string {
  const [, depth, bullet, delimiter] = MARKER.exec(there)!
  const [own, , ownBullet] = MARKER.exec(now)!
  const rest = now.slice(own.length)
  // A bullet before more of itself would read as a rule.
  const marker = ownBullet ? (rest.trimStart().startsWith(bullet!) ? ownBullet : bullet!) : `${NUMBER.exec(own)![0]}${delimiter}`
  return depth + marker + rest
}

function entries(lines: Line[]): Entry[] {
  const out: Entry[] = []
  let gap: string[] = []
  /** The columns of the lines that hold this one. */
  const above: number[] = []
  for (const line of lines) {
    if (!line.text.trim()) gap.push(line.text)
    else {
      const column = indent(line.text)
      while (above.length && above[above.length - 1]! >= column) above.pop()
      out.push({ ...line, gap, depth: above.push(column) - 1 })
      gap = []
    }
  }
  return out
}

function stored(source: string): { lines: Piece[]; tail: string; eol: string } {
  const parts = source.split(LINE_BREAKS)
  const lines: Piece[] = []
  let lead = ''
  let gap = ''
  for (let k = 0; k < parts.length; k += 2) {
    const text = parts[k]!
    const eol = parts[k + 1] ?? ''
    if (!text.trim()) {
      gap += text + eol
      continue
    }
    lines.push({ text, gap, lead })
    lead = eol
    gap = ''
  }
  return { lines, tail: lead + gap, eol: parts[1] ?? '\n' }
}

/** The pairs of the longest common subsequence, as [index in a, index in b]. */
function common(a: string[], b: string[]): [number, number][] {
  // Most of a text is the same at both ends after an edit, and the table below only has to cover what is between.
  let head = 0
  while (head < a.length && head < b.length && a[head] === b[head]) head++
  let tail = 0
  while (tail < a.length - head && tail < b.length - head && a[a.length - 1 - tail] === b[b.length - 1 - tail]) tail++
  const pairs = Array.from({ length: head }, (_, k): [number, number] => [k, k])

  const rows = a.length - head - tail
  const columns = b.length - head - tail
  const length = Array.from({ length: rows + 1 }, () => new Array<number>(columns + 1).fill(0))
  for (let i = rows - 1; i >= 0; i--)
    for (let j = columns - 1; j >= 0; j--)
      length[i]![j] = a[head + i] === b[head + j] ? length[i + 1]![j + 1]! + 1 : Math.max(length[i + 1]![j]!, length[i]![j + 1]!)
  let i = 0
  let j = 0
  while (i < rows && j < columns) {
    if (a[head + i] === b[head + j]) pairs.push([head + i++, head + j++])
    else if (length[i + 1]![j]! >= length[i]![j + 1]!) i++
    else j++
  }
  for (let k = tail; k > 0; k--) pairs.push([a.length - k, b.length - k])
  return pairs
}

/**
 * Puts the stored lines back into the new text. `unit` is what is compared: a line, or a whole top-level block.
 * `base` is the stored text as the editor writes it, so its lines answer one to one to the stored lines. The answer has
 * one piece for each of the new lines.
 */
function merge(source: ReturnType<typeof stored>, base: Entry[], next: Entry[], unit: Grouping): Piece[] {
  const from = unit(base)
  const to = unit(next)
  const pairs = common(
    from.map((u) => u.key),
    to.map((u) => u.key),
  )
  /** For each new line, the stored line it is unchanged from, or else the one it replaces. */
  const kept = new Map<number, number>()
  const replaced = new Map<number, number>()
  const stretch = (units: Unit[], a: number, b: number) => units.slice(a, b).flatMap((u) => u.lines)
  let i = 0
  let j = 0
  for (const [a, b] of [...pairs, [from.length, to.length] as [number, number]]) {
    // Between two unchanged units, the lines that came stand for the lines that went that they are most like.
    const old = stretch(from, i, a)
    const now = stretch(to, j, b)
    for (const [o, n] of replacements(old.map((k) => base[k]!.text), now.map((k) => next[k]!.text))) replaced.set(now[n]!, old[o]!)
    if (a < from.length) from[a]!.lines.forEach((line, n) => kept.set(to[b]!.lines[n]!, line))
    i = a + 1
    j = b + 1
  }

  /** The stored indentation of each depth, from the lines placed so far, and the column the editor writes it at. */
  const levels: { depth: number; column: number; there: string }[] = []
  const reindent = ({ text, depth }: Entry) => {
    const column = indent(text)
    // Text at the margin has left the list, whatever indentation the list was stored with.
    if (!column && !MARKER.test(text)) return text
    let k = levels.length - 1
    while (k >= 0 && levels[k]!.depth > depth) k--
    const level = levels[k]
    return level ? level.there + ' '.repeat(Math.max(0, column - level.column)) + text.slice(column) : text
  }
  const nearOf = (n: number) => kept.get(n) ?? replaced.get(n)
  const texts = next.map((entry, n) => {
    const near = nearOf(n)
    let text: string
    if (kept.has(n)) text = source.lines[near!]!.text
    else if (near !== undefined) text = respell(source.lines[near]!.text, base[near]!.text, entry.text, reindent(entry), counts(next, n), base[near]!.depth === entry.depth)
    else text = reindent(entry)
    if (near !== undefined) {
      const { depth } = base[near]!
      while (levels.length && levels[levels.length - 1]!.depth >= depth) levels.pop()
      levels.push({ depth, column: indent(entry.text), there: INDENT.exec(source.lines[near]!.text)![0] })
    }
    return text
  })
  // A new list line is spelled like the one beside it, as that one is about to be saved.
  next.forEach(({ text }, n) => {
    const near = nearOf(n)
    if ((near !== undefined && kind(base[near]!.text) === kind(text)) || !MARKER.test(text)) return
    const there = neighbour(next, n, (m) => (m < n || nearOf(m) !== undefined ? texts[m] : undefined))
    if (there !== undefined) texts[n] = borrow(there, text)
  })

  return next.map((entry, n) => {
    const near = nearOf(n)
    const line = near === undefined ? undefined : source.lines[near]!

    // The stored gap stays where the empty lines the editor writes here are the ones it wrote before. No empty line at
    // all only said something between the two lines it was stored between.
    const follows = near !== undefined && (n ? nearOf(n - 1) === near - 1 : near === 0)
    const unmoved = near !== undefined && JSON.stringify(base[near]!.gap) === JSON.stringify(entry.gap) && (follows || (entry.gap.length > 0 && line!.gap !== ''))
    const written = piece(entry, n, source.eol)
    return { lead: n ? (unmoved && line!.lead) || source.eol : '', gap: unmoved ? line!.gap : written.gap, text: texts[n]! }
  })
}

/** A line as the editor writes it. */
function piece(entry: Entry, n: number, eol: string): Piece {
  return { lead: n ? eol : '', gap: entry.gap.map((blank) => blank + eol).join(''), text: entry.text }
}

const join = (pieces: Piece[], tail: string) => pieces.map(({ lead, gap, text }) => lead + gap + text).join('') + tail

/**
 * For when no merge reads right as a whole, because one stored line says something else in its new place: the text the
 * editor writes, with the stored spellings put back wherever the text still `fits`. All are tried at once, then by
 * halves, so that lines which need each other go back together and a long text is not read once for every line.
 */
function restore(written: Piece[], merged: Piece[], tail: string, fits: (markdown: string) => boolean): string {
  const out = [...written]
  const tryOut = (lines: number[], pieces: Piece[]) => {
    const before = lines.map((n) => out[n]!)
    lines.forEach((n, k) => (out[n] = pieces[k]!))
    const ok = fits(join(out, tail))
    if (!ok) lines.forEach((n, k) => (out[n] = before[k]!))
    return ok
  }
  const putBack = (lines: number[]) => {
    if (!lines.length || tryOut(lines, lines.map((n) => merged[n]!))) return
    if (lines.length > 1) {
      const half = lines.length >> 1
      putBack(lines.slice(0, half))
      putBack(lines.slice(half))
      return
    }
    // One line on its own: with the editor's empty lines, then also with the editor's indentation.
    const n = lines[0]!
    const mine = merged[n]!
    const own = written[n]!
    if (!tryOut(lines, [{ ...own, text: mine.text }]))
      tryOut(lines, [{ ...own, text: INDENT.exec(own.text)![0] + mine.text.trimStart() }])
  }
  const differs = (n: number) => JSON.stringify(merged[n]) !== JSON.stringify(written[n])
  putBack(written.map((_, n) => n).filter(differs))
  return join(out, tail)
}

type Grouping = (list: Entry[]) => Unit[]
const byLine: Grouping = (list) => list.map((_, k) => ({ key: keyOf(list, k), lines: [k] }))
/** Lines that `goesOn` says belong to the one above are compared with it. */
const joining = (goesOn: (entry: Entry, above: Entry) => boolean): Grouping => (list) => {
  const units: Unit[] = []
  list.forEach((entry, k) => {
    if (k && goesOn(entry, list[k - 1]!)) {
      const unit = units[units.length - 1]!
      unit.key += `\n${entry.gap.length}\n${keyOf(list, k)}`
      unit.lines.push(k)
    } else units.push({ key: keyOf(list, k), lines: [k] })
  })
  return units
}

/** A header that is written wider than it was stored needs a delimiter as wide. */
const byTableHead = joining((entry) => !!entry.delimiter)
const byBlock = joining((entry, above) => entry.block === above.block)

/** Closest to the stored spelling first. */
const GROUPINGS: Grouping[] = [byLine, byTableHead, byBlock]

/** `source` is the stored text the document was read from. */
export function keepSource(source: string, doc: JSONContent, options: ReadOptions = {}): string {
  const loaded = readMarkdown(source, options)
  const baseLines = writeLines(loaded)
  const nextLines = writeLines(doc)
  const written = writeMarkdown(doc)
  const unchanged = baseLines.length === nextLines.length && baseLines.every((line, k) => line.text === nextLines[k]!.text)
  if (unchanged) return source

  const original = stored(source)
  const base = entries(baseLines)
  // A fence left open takes in whatever is written after it, and the stored lines must still answer one to one.
  if (base.length !== original.lines.length || !nextLines.length) return written
  const next = entries(nextLines)
  const read = (markdown: string) => readMarkdown(markdown, options)
  const reads = (tree: JSONContent, loose: boolean) => JSON.stringify(shape(tree, loose))
  const onScreen = reads(doc, false)
  const tried: { pieces: Piece[]; markdown: string; tree: JSONContent }[] = []
  // The first that reads as the document on screen is the answer.
  for (const grouping of GROUPINGS) {
    const pieces = merge(original, base, next, grouping)
    const markdown = join(pieces, original.tail)
    const tree = read(markdown)
    if (reads(tree, false) === onScreen) return markdown
    tried.push({ pieces, markdown, tree })
  }
  const asWritten = read(written)
  // A document can hold something no text says: then the stored lines stay as long as they mean what the editor writes.
  const loose = reads(asWritten, false) !== onScreen
  const meaning = reads(asWritten, loose)
  const fits = (tree: JSONContent) => reads(tree, loose) === meaning
  const whole = tried.find(({ tree }) => fits(tree))
  if (whole) return whole.markdown
  const plain = next.map((entry, n) => piece(entry, n, original.eol))
  return restore(plain, tried[0]!.pieces, original.tail, (markdown) => fits(read(markdown)))
}
