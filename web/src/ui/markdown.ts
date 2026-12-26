/** A small Markdown subset: what agents and people write in issues and comments. */
import { fileIdOfUrl } from '../replica/files'

export type Inline =
  | { t: 'text'; text: string }
  | { t: 'br' }
  | { t: 'strong' | 'em'; children: Inline[] }
  | { t: 'code'; text: string }
  | { t: 'link'; href: string; children: Inline[] }
  | { t: 'mention'; id: string }
  | { t: 'issue'; key: string }
  /** A picture or video of one of the issue files; which one is told by the file's type. */
  | { t: 'file'; id: string; alt: string }

export type Align = 'left' | 'center' | 'right' | null

type TaskBlockItem = { checked: boolean; children: Inline[]; nested?: Block[] }

export type Block =
  | { t: 'p'; children: Inline[] }
  | { t: 'h'; level: number; children: Inline[] }
  /** `nested` is what sits indented under an item, at the item's index; absent when nothing does. */
  | { t: 'ul'; items: Inline[][]; nested?: (Block[] | undefined)[] }
  /** `start` is the number the first item was written with, so the list keeps the numbers it was stored with. */
  | { t: 'ol'; start: number; items: Inline[][]; nested?: (Block[] | undefined)[] }
  | { t: 'quote'; children: Inline[] }
  | { t: 'tasks'; items: TaskBlockItem[] }
  | { t: 'pre'; text: string; lang?: string }
  | { t: 'hr' }
  /** Every row has as many cells as `align` and `head`: what a row lacks is empty. */
  | { t: 'table'; align: Align[]; head: Inline[][]; rows: Inline[][][] }

export const SAFE_HREF = /^(https?:\/\/|mailto:|\/)/i
export const FENCE = '```'
export const BULLET = /^\s*[-*]\s+(.*)$/
export const NUMBERED = /^\s*\d+[.)]\s+(.*)$/
const NUMBER_OF_MARKER = /^\s*(\d+)/
export const TASK = /^\s*[-*]\s+\[([ xX])\]\s+(.*)$/
export const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/
export const HEADING = /^(#{1,4})\s+(.*)$/
export const QUOTE = /^>\s?(.*)$/
/** How much deeper than an item's marker a line starts to be part of that item. */
export const NEST_INDENT = 2
const TAB_WIDTH = 4
/** What the editor writes for an empty item that a bare marker would not keep one. */
export const EMPTY_ITEM = '&nbsp;'

// One alternative per inline form; the first that matches at the earliest position wins. The editor reads with it too.
export const INLINE =
  /@\{(\w+)\}|`([^`\n]+)`|\*\*(.+?)\*\*|(?<![*\w])\*(?!\s)(.+?)(?<!\s)\*(?![*\w])|\[([^\]\n]+)\]\(([^)\s]+)\)|(?<![\w-])([A-Z][A-Z0-9]{1,9}-\d+)(?![\w-])|!\[([^\]\n]*)\]\(([^)\s]+)\)|(?<!\w)([hH][tT][tT][pP][sS]?:\/\/[^\s<>"'`]+)/

/** A bare URL leaves its sentence punctuation and any unmatched closing paren in the surrounding text. */
export function trimUrl(raw: string): string {
  let url = raw
  for (;;) {
    const next = url.replace(/[.,;:!?]$/, '')
    if (next !== url) {
      url = next
      continue
    }
    if (url.endsWith(')')) {
      const open = url.split('(').length - 1
      const close = url.split(')').length - 1
      if (close > open) {
        url = url.slice(0, -1)
        continue
      }
    }
    return url
  }
}

export function parseInline(src: string, autolink = true): Inline[] {
  const out: Inline[] = []
  let rest = src
  while (rest) {
    const m = INLINE.exec(rest)
    if (!m) break
    if (m.index) out.push({ t: 'text', text: rest.slice(0, m.index) })
    let consumed = m[0].length
    if (m[1] !== undefined) out.push({ t: 'mention', id: m[1] })
    else if (m[2] !== undefined) out.push({ t: 'code', text: m[2] })
    else if (m[3] !== undefined) out.push({ t: 'strong', children: parseInline(m[3], autolink) })
    else if (m[4] !== undefined) out.push({ t: 'em', children: parseInline(m[4], autolink) })
    else if (m[7] !== undefined) out.push({ t: 'issue', key: m[7] })
    else if (m[9] !== undefined) out.push(image(m[0], m[8]!, m[9]))
    else if (m[10] !== undefined) {
      if (!autolink) out.push({ t: 'text', text: m[0] })
      else {
        const url = trimUrl(m[10])
        consumed = url.length
        if (SAFE_HREF.test(url)) out.push({ t: 'link', href: url, children: [{ t: 'text', text: url }] })
        else out.push({ t: 'text', text: url })
      }
    } else if (m[6] !== undefined) {
      if (SAFE_HREF.test(m[6])) out.push({ t: 'link', href: m[6], children: unissue(parseInline(m[5]!, false)) })
      else out.push({ t: 'text', text: m[0] })
    } else out.push({ t: 'text', text: m[0] })
    rest = rest.slice(m.index + consumed)
  }
  if (rest) out.push({ t: 'text', text: rest })
  return merge(out)
}

/**
 * `![alt](url)` shows a picture only for one of our own files. Any other address stays a link the reader may follow:
 * nothing is fetched from a page the writer chose just because it was read.
 */
function image(whole: string, alt: string, url: string): Inline {
  const id = fileIdOfUrl(url)
  if (id) return { t: 'file', id, alt }
  if (SAFE_HREF.test(url)) return { t: 'link', href: url, children: [{ t: 'text', text: alt || url }] }
  return { t: 'text', text: whole }
}

/** A link's label is not a place for another link: a key in it stays text. */
const unissue = (parts: Inline[]): Inline[] => merge(parts.map((p): Inline => (p.t === 'issue' ? { t: 'text', text: p.key } : p)))

/** Neighbouring plain text runs read as one. */
function merge(parts: Inline[]): Inline[] {
  const out: Inline[] = []
  for (const p of parts) {
    const last = out[out.length - 1]
    if (p.t === 'text' && last?.t === 'text') last.text += p.text
    else out.push(p)
  }
  return out
}

/** Lines of one paragraph, joined by hard breaks. */
function lines(src: string[]): Inline[] {
  return src.flatMap((l, k) => (k ? [{ t: 'br' } as Inline, ...parseInline(l)] : parseInline(l)))
}

const indentOf = (line: string) => /^[ \t]*/.exec(line)![0].replace(/\t/g, ' '.repeat(TAB_WIDTH)).length

/** What is nested under the item whose marker is on line `at`, moved to the margin, and the last line it takes. */
export function itemBody(input: string[], at: number): { body: string[]; end: number } {
  const inside = indentOf(input[at]!) + NEST_INDENT
  const body: string[] = []
  let end = at
  for (let k = at + 1; k < input.length; k++) {
    const line = input[k]!
    if (!line.trim()) {
      body.push('')
      continue
    }
    if (indentOf(line) < inside) break
    body.push(line)
    end = k
  }
  body.length = end - at
  if (!body.length) return { body, end }
  const depth = indentOf(body.find((l) => l.trim())!)
  return { body: body.map((l) => ' '.repeat(Math.max(0, indentOf(l) - depth)) + l.replace(/^[ \t]*/, '')), end }
}

/** The text of the item whose marker is on line `at`, what is nested under it, and the last line it takes. */
function item(input: string[], at: number, text: string, budget: Budget): { children: Inline[]; nested?: Block[]; end: number } {
  const children = text === EMPTY_ITEM ? [] : parseInline(text)
  const { body, end } = itemBody(input, at)
  if (!body.length) return { children, end }
  const nested = parseMarkdown(body.join('\n'), budget)
  // A line of text right under the marker's line goes on with the item's own text.
  const [first] = nested
  if (body[0] && first?.t === 'p') {
    nested.shift()
    children.push({ t: 'br' }, ...first.children)
  }
  return nested.length ? { children, nested, end } : { children, end }
}

const DELIMITER_CELL = /^:?-+:?$/
// A code span, an escaped pipe, a pipe that splits, or a run of anything else.
const ROW_TOKEN = /`[^`]+`|\\\||\||[^`\\|]+|[^]/g
const BLOCK_STARTS = [BULLET, NUMBERED, RULE, HEADING, QUOTE]

/** The cells of a table row, or null when no pipe splits the line. */
function cellsOf(line: string): string[] | null {
  const cells = ['']
  const tokens = line.trim().match(ROW_TOKEN) ?? []
  for (const token of tokens) {
    if (token === '|') cells.push('')
    // `\|` is a pipe, in a code span too.
    else cells[cells.length - 1] += token.replaceAll('\\|', '|')
  }
  if (cells.length === 1) return null
  if (tokens[0] === '|') cells.shift()
  if (tokens[tokens.length - 1] === '|') cells.pop()
  return cells.map((c) => c.trim())
}

function alignOf(cell: string): Align {
  const right = cell.endsWith(':')
  if (cell.startsWith(':')) return right ? 'center' : 'left'
  return right ? 'right' : null
}

const endsTable = (line: string) => !line.includes('|') || line.trim().startsWith(FENCE) || BLOCK_STARTS.some((re) => re.test(line))

// A bigger table is left as text: padding its rows would build far more cells than were written. The tables
// of one text share the cells, since a reader builds them all at once.
export const MAX_COLUMNS = 50
export const MAX_CELLS = 5000
/** The cells the rest of a text may still spend on tables. */
export type Budget = { cells: number }
/** The Markdown of each cell, the header's row first. Every row has a cell for each column. */
export type TableLines = { align: Align[]; rows: string[][] }

/**
 * The table whose header is on line `at`, and the last line it takes. A row with more cells than the header
 * widens the table: GFM would drop them, and a reader here never hides text. The lines are null when the table
 * is over the limits or the budget, and all of them are then text.
 */
export function tableAt(input: string[], at: number, budget: Budget): { lines: TableLines | null; end: number } | null {
  const head = cellsOf(input[at]!)
  const delimiter = head && cellsOf(input[at + 1] ?? '')
  if (!head?.length || !delimiter || delimiter.length !== head.length || !delimiter.every((c) => DELIMITER_CELL.test(c))) return null
  const rows = [head]
  let end = at + 1
  while (end + 1 < input.length && !endsTable(input[end + 1]!)) rows.push(cellsOf(input[++end]!) ?? [input[end]!.trim()])
  const width = rows.reduce((widest, r) => Math.max(widest, r.length), 0)
  const size = width * rows.length
  if (width > MAX_COLUMNS || size > budget.cells) return { lines: null, end }
  budget.cells -= size
  const columns = Array.from({ length: width }, (_, i) => i)
  return { lines: { align: columns.map((i) => alignOf(delimiter[i] ?? '')), rows: rows.map((row) => columns.map((i) => row[i] ?? '')) }, end }
}

export function parseMarkdown(src: string, budget: Budget = { cells: MAX_CELLS }): Block[] {
  const blocks: Block[] = []
  const input = src.replace(/\r\n?/g, '\n').split('\n')
  let para: string[] = []
  const flush = () => {
    if (para.length) blocks.push({ t: 'p', children: lines(para) })
    para = []
  }

  for (let k = 0; k < input.length; k++) {
    const line = input[k]!
    if (line.trim().startsWith(FENCE)) {
      flush()
      const lang = line.trim().slice(FENCE.length).trim().split(/\s+/)[0]
      const body: string[] = []
      for (k++; k < input.length && !input[k]!.trim().startsWith(FENCE); k++) body.push(input[k]!)
      blocks.push(lang ? { t: 'pre', text: body.join('\n'), lang } : { t: 'pre', text: body.join('\n') })
      continue
    }
    if (!line.trim()) {
      flush()
      continue
    }
    if (RULE.test(line)) {
      flush()
      blocks.push({ t: 'hr' })
      continue
    }
    const heading = HEADING.exec(line)
    if (heading) {
      flush()
      blocks.push({ t: 'h', level: heading[1]!.length, children: parseInline(heading[2]!) })
      continue
    }
    if (TASK.test(line)) {
      flush()
      const items: TaskBlockItem[] = []
      for (; k < input.length && TASK.test(input[k]!); k++) {
        const t = TASK.exec(input[k]!)!
        const { end, ...read } = item(input, k, t[2]!, budget)
        items.push({ checked: t[1] !== ' ', ...read })
        k = end
      }
      k--
      blocks.push({ t: 'tasks', items })
      continue
    }
    const list = BULLET.test(line) ? { t: 'ul' as const, re: BULLET } : NUMBERED.test(line) ? { t: 'ol' as const, re: NUMBERED } : null
    if (list) {
      flush()
      const read: ReturnType<typeof item>[] = []
      for (; k < input.length && list.re.test(input[k]!) && !TASK.test(input[k]!); k++) {
        read.push(item(input, k, list.re.exec(input[k]!)![1]!, budget))
        k = read[read.length - 1]!.end
      }
      k--
      const items = read.map((r) => r.children)
      const block = list.t === 'ol' ? { t: 'ol' as const, start: Number(NUMBER_OF_MARKER.exec(line)![1]), items } : { t: 'ul' as const, items }
      blocks.push(read.some((r) => r.nested) ? { ...block, nested: read.map((r) => r.nested) } : block)
      continue
    }
    const quote = QUOTE.exec(line)
    if (quote) {
      flush()
      const body: string[] = []
      for (; k < input.length && QUOTE.test(input[k]!); k++) body.push(QUOTE.exec(input[k]!)![1]!)
      k--
      blocks.push({ t: 'quote', children: lines(body) })
      continue
    }
    const read = tableAt(input, k, budget)
    if (read?.lines) {
      flush()
      const [head, ...rows] = read.lines.rows.map((row) => row.map((cell) => parseInline(cell)))
      blocks.push({ t: 'table', align: read.lines.align, head: head!, rows })
      k = read.end
      continue
    }
    // An over-sized table is taken whole, so no later line of it starts a smaller one.
    if (read) while (k < read.end) para.push(input[k++]!)
    para.push(input[k]!)
  }
  flush()
  return blocks
}
