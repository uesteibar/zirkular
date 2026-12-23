/**
 * What the editor saves: the stored text wherever the person changed nothing, line by line, and the editor's own
 * spelling only for the lines that changed.
 */
import type { JSONContent } from '@tiptap/core'
import { readMarkdown, type ReadOptions } from './readMarkdown'
import { type Line, writeLines, writeMarkdown } from './writeMarkdown'

/** A non-blank line and the empty lines before it. */
type Entry = { text: string; block: number; gap: string[] }
/** The same line as stored, with what stood between it and the line before. */
type Stored = { text: string; gap: string; lead: string }
type Unit = { key: string; lines: number[] }

const LINE_BREAKS = /(\r\n|\r|\n)/
/** Indentation and marker: what a changed line may keep of its stored spelling. */
const PREFIX = /^\s*(?:(?:[-*+]|\d+[.)])(?:\s+\[[ xX]\])?\s+|>\s?|#{1,4}\s+)?/
const INDENT = /^\s*/
const ORDERED = /\d+[.)]/
const BOX = /\[[ xX]\]/

/** What the text says about a node; the editor's other attributes are its own. */
const SAID = ['level', 'start', 'language', 'open', 'checked', 'id', 'key', 'src', 'alt']
const ITEMS = new Set(['listItem', 'taskItem'])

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
  node.content?.forEach((child, k) => {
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
const kind = (line: string) => PREFIX.exec(line)![0].replace(ORDERED, '1.').replace(BOX, '[]').replace(/\s+/g, ' ').trim()

/**
 * A changed line in the stored spelling of its marker: `before` and `now` are how the editor wrote it then and writes
 * it now, `moved` is `now` at the stored depth. A box that was ticked or cleared takes the new tick.
 */
function respell(there: string, before: string, now: string, moved: string): string {
  const [old, was, is] = [there, before, now].map((line) => PREFIX.exec(line)![0]) as [string, string, string]
  const content = now.slice(is.length)
  if (was === is) return old + content
  // Another kind of line altogether has nothing of its old spelling to keep.
  if (was.trimStart().replace(BOX, '[]') !== is.trimStart().replace(BOX, '[]')) return moved
  const box = BOX.exec(is)?.[0]
  const marker = box && BOX.exec(was)?.[0] !== box ? old.replace(BOX, box) : old
  return (was.trimStart() === was && is.trimStart() === is ? marker : INDENT.exec(moved)![0] + marker.trimStart()) + content
}

function entries(lines: Line[]): Entry[] {
  const out: Entry[] = []
  let gap: string[] = []
  for (const line of lines) {
    if (!line.text.trim()) gap.push(line.text)
    else {
      out.push({ text: line.text, block: line.block, gap })
      gap = []
    }
  }
  return out
}

function stored(source: string): { lines: Stored[]; tail: string; eol: string } {
  const parts = source.split(LINE_BREAKS)
  const lines: Stored[] = []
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
 * `base` is the stored text as the editor writes it, so its lines answer one to one to the stored lines.
 * `plain` leaves every changed line as the editor writes it.
 */
function merge(source: ReturnType<typeof stored>, base: Entry[], next: Entry[], unit: (list: Entry[]) => Unit[], plain: boolean): string {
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
    // Between two unchanged units, the lines that went and the lines that came pair up in order, marker to marker.
    let old = stretch(from, i, a)
    for (const line of stretch(to, j, b)) {
      const found = old.findIndex((o) => kind(base[o]!.text) === kind(next[line]!.text))
      if (found < 0) continue
      replaced.set(line, old[found]!)
      old = old.slice(found + 1)
    }
    if (a < from.length) from[a]!.lines.forEach((line, n) => kept.set(to[b]!.lines[n]!, line))
    i = a + 1
    j = b + 1
  }

  /** Indentation as written by the editor → as stored, from the lines placed so far. */
  const columns: [written: number, stored: number][] = []
  const reindent = (line: string) => {
    const column = indent(line)
    for (let k = columns.length - 1; k >= 0; k--) {
      const [written, there] = columns[k]!
      if (written <= column) return ' '.repeat(Math.max(0, there + column - written)) + line.slice(column)
    }
    return line
  }

  let out = ''
  let previous = -2
  next.forEach((entry, n) => {
    const same = kept.get(n)
    const near = same ?? replaced.get(n)
    const line = near === undefined ? undefined : source.lines[near]!
    let text: string
    if (same !== undefined) text = line!.text
    else if (plain) text = entry.text
    else if (line) text = respell(line.text, base[near!]!.text, entry.text, reindent(entry.text))
    else text = reindent(entry.text)

    // The stored gap stays where the empty lines the editor writes here are the ones it wrote before.
    const unmoved = near !== undefined && JSON.stringify(base[near]!.gap) === JSON.stringify(entry.gap) && (near === previous + 1 || entry.gap.length > 0)
    const gap = unmoved ? line!.gap : entry.gap.map((blank) => blank + source.eol).join('')
    if (n) out += (unmoved && line!.lead) || source.eol
    out += gap + text

    if (near !== undefined) {
      const written = indent(base[near]!.text)
      while (columns.length && columns[columns.length - 1]![0] >= written) columns.pop()
      columns.push([written, indent(source.lines[near]!.text)])
      previous = near
    }
  })
  return out + source.tail
}

const byLine = (list: Entry[]): Unit[] => list.map((e, k) => ({ key: e.text, lines: [k] }))
const byBlock = (list: Entry[]): Unit[] => {
  const units: Unit[] = []
  list.forEach((entry, k) => {
    if (k && list[k - 1]!.block === entry.block) {
      const unit = units[units.length - 1]!
      unit.key += `\n${entry.gap.length}\n${entry.text}`
      unit.lines.push(k)
    } else units.push({ key: entry.text, lines: [k] })
  })
  return units
}

const CANDIDATES = [
  [byLine, false],
  [byLine, true],
  [byBlock, false],
  [byBlock, true],
] as const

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
  const tried: [markdown: string, tree: JSONContent][] = []
  // Closest to the stored spelling first. One that reads as the document on screen is the answer.
  for (const [unit, plain] of CANDIDATES) {
    const merged = merge(original, base, next, unit, plain)
    const tree = read(merged)
    if (reads(tree, false) === onScreen) return merged
    tried.push([merged, tree])
  }
  const asWritten = read(written)
  if (reads(asWritten, false) === onScreen) return written
  // The document holds something no text says: keep the stored lines as long as they mean what the editor writes.
  const meaning = reads(asWritten, true)
  return tried.find(([, tree]) => reads(tree, true) === meaning)?.[0] ?? written
}
