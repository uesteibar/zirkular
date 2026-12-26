/**
 * The editor's document to Markdown, in the one spelling the editor chooses. Text is written as it stands, with no
 * escapes and no entities: the reader has neither. `keepSource.ts` puts the stored spelling back where nothing changed.
 */
import type { JSONContent } from '@tiptap/core'
import { type Align, EMPTY_ITEM, FENCE, NEST_INDENT, trimUrl } from '../ui/markdown'
import { FILE_NODE, ISSUE_NODE, MENTION_NODE, TABLE_NODE } from './nodeNames'

/** A line of the written text, and which top-level block it belongs to. `delimiter`: it is the one under a table's header. */
export type Line = { text: string; block: number; delimiter?: boolean }

/**
 * `last`: nothing is written after this in the whole text, so a trailing space would be trimmed away.
 * `final`: nothing follows inside the same item (or the text), where an open fence may stay open.
 */
type Place = { last: boolean; final: boolean }

type Mark = NonNullable<JSONContent['marks']>[number]

const BULLET = '- '
/** For an item starting with a dash: after `- `, dashes make a rule. */
const OTHER_BULLET = '* '
const RULE = '---'
const QUOTE = '>'
/** Outermost first, when two marks cover the same words. */
const MARK_ORDER = ['bold', 'italic', 'link']
const EMPHASIS = { bold: '**', italic: '*' }
const LIST_TYPES = new Set(['bulletList', 'orderedList', 'taskList'])
/** What the reader reads back as the same address when it stands on its own. */
const BARE_ADDRESS = /^https?:\/\/[^\s<>"'`]+$/i
/** What may follow a bare address without becoming part of it. */
const AFTER_ADDRESS = /^(?:$|[\s<>"'`]|[.,;:!?)]+(?:\s|$))/
/** Enough indentation for the reader to take a line under a list into its last item. */
const JOINS_THE_ITEM = /^(?:\t|[ \t]{2,})[ \t]*/
const PIPE = '|'
const DELIMITERS: Record<NonNullable<Align>, string> = { left: ':--', center: ':-:', right: '--:' }
const PLAIN_DELIMITER = '---'
/** The line of a table its delimiter is on. */
const DELIMITER_LINE = 1
const EDGE_SPACES = /^(\s*)([\s\S]*?)(\s*)$/

const same = (a: Mark, b: Mark) => a.type === b.type && a.attrs?.href === b.attrs?.href
const has = (node: JSONContent | undefined, mark: Mark) => !!node?.marks?.some((m) => same(m, mark))

function atomText(node: JSONContent): string {
  switch (node.type) {
    case 'text':
      return node.text!
    case MENTION_NODE:
      return `@{${node.attrs?.id}}`
    case ISSUE_NODE:
      return String(node.attrs?.key)
    case FILE_NODE:
      return `![${node.attrs?.alt ?? ''}](${node.attrs?.src})`
    default:
      return ''
  }
}

/** The reader does not read italics that start or end with a space: the spaces go outside. */
function expelSpaces(nodes: JSONContent[]): JSONContent[] {
  const italic: Mark = { type: 'italic' }
  return nodes.flatMap((node, k) => {
    if (node.type !== 'text' || !has(node, italic)) return [node]
    const [, lead, core, trail] = EDGE_SPACES.exec(node.text!)!
    const outside = (value: string, neighbour: JSONContent | undefined) =>
      value ? [{ ...node, text: value, marks: node.marks!.filter((m) => m.type !== italic.type || has(neighbour, m)) }] : []
    return [...outside(lead!, nodes[k - 1]), ...(core ? [{ ...node, text: core }] : []), ...outside(trail!, nodes[k + 1])]
  })
}

/** One line of inline content. */
function segment(content: JSONContent[]): string {
  const nodes = expelSpaces(content)
  let out = ''
  const open: { mark: Mark; close: string }[] = []
  const extent = (mark: Mark, from: number) => {
    let to = from
    while (to < nodes.length && has(nodes[to], mark)) to++
    return to - from
  }
  const closeFrom = (depth: number) => {
    while (open.length > depth) out += open.pop()!.close
  }
  const bare = (href: string, from: number) => {
    const run = nodes.slice(from, from + extent({ type: 'link', attrs: { href } }, from))
    const after = nodes[from + run.length]
    const words = run.map((n) => n.text).join('')
    // Words that run on past their address were typed onto its end: the link is now what they say, less any
    // punctuation the reader leaves outside it.
    const typedOn = words.length > href.length && trimUrl(words).startsWith(href)
    return (
      // A mark on only part of the address would be written inside it.
      run.every((n) => n.type === 'text' && n.marks!.every((m) => m.type !== 'code' && run.every((o) => has(o, m)))) &&
      BARE_ADDRESS.test(words) &&
      (typedOn || (words === href && trimUrl(href) === href)) &&
      !/\w$/.test(out) &&
      AFTER_ADDRESS.test(after ? atomText(after) : '')
    )
  }

  nodes.forEach((node, k) => {
    const marks = (node.marks ?? []).filter((m) => MARK_ORDER.includes(m.type))
    let keep = 0
    while (keep < open.length && marks.some((m) => same(m, open[keep]!.mark))) keep++
    closeFrom(keep)
    const added = marks
      .filter((m) => !open.some((o) => same(o.mark, m)))
      .sort((a, b) => extent(b, k) - extent(a, k) || MARK_ORDER.indexOf(a.type) - MARK_ORDER.indexOf(b.type))
    for (const mark of added) {
      if (mark.type !== 'link') {
        const fence = EMPHASIS[mark.type as keyof typeof EMPHASIS]
        out += fence
        open.push({ mark, close: fence })
        continue
      }
      const href = String(mark.attrs?.href ?? '')
      const address = href.replace(/ /g, '%20').replace(/\)/g, '%29')
      if (bare(href, k)) open.push({ mark, close: '' })
      // The reader ends a label at the first `]`, so words holding one are followed by the address instead.
      else if (nodes.slice(k, k + extent(mark, k)).some((n) => atomText(n).includes(']'))) open.push({ mark, close: ` (${address})` })
      else {
        out += '['
        open.push({ mark, close: `](${address})` })
      }
    }
    const written = atomText(node)
    // Code holding a backtick has no spelling the reader reads: the characters matter more than the look.
    const code = node.type === 'text' && node.marks?.some((m) => m.type === 'code') && !written.includes('`')
    out += code ? `\`${written}\`` : written
  })
  closeFrom(0)
  return out
}

/** A textblock's lines: a hard break ends one. */
function textLines(content: JSONContent[] = []): string[] {
  const parts: JSONContent[][] = [[]]
  for (const node of content) {
    if (node.type === 'hardBreak') parts.push([])
    else parts[parts.length - 1]!.push(node)
  }
  return parts.map(segment)
}

function listItem(node: JSONContent, marker: string, column: number, place: Place): string[] {
  const [first, ...under] = node.content ?? []
  const [head = '', ...more] = textLines(first?.content)
  const pad = (line: string) => (line ? ' '.repeat(column) + line : line)
  const blocks = under.filter(writes)
  const nested = siblings(blocks, { last: place.last, final: true }, (prev, next) => next.type === 'paragraph' || prev?.type === next.type)
  // A paragraph straight under the marker's line would read as more of the item's own text.
  if (blocks[0]?.type === 'paragraph') nested.unshift('')
  // A bare marker is lost when it ends the text, which is trimmed, and reads as a heading underline to other
  // Markdown readers when something is nested under it. A box keeps a task from both, except at the very end.
  const needsMark = !head && !more.length && (nested.length ? !marker.includes(']') : place.last)
  return [marker + (needsMark ? EMPTY_ITEM : head.trimStart()), ...more.map(pad), ...nested.map(pad)]
}

/** The header, its delimiter and a line for each row. A pipe in a cell is escaped in code too, where it would also part two cells. */
function table(node: JSONContent): string[] {
  const line = (cells: string[]) => `${PIPE} ${cells.join(` ${PIPE} `)} ${PIPE}`
  const [head = [], ...rows] = (node.content ?? []).map((row) => row.content ?? [])
  const words = (row: JSONContent[]) => row.map((cell) => segment(cell.content ?? []).trim().replaceAll(PIPE, `\\${PIPE}`))
  const delimiter = head.map((cell) => DELIMITERS[cell.attrs?.align as NonNullable<Align>] ?? PLAIN_DELIMITER)
  return [line(words(head)), line(delimiter), ...rows.map((row) => line(words(row)))]
}

function block(node: JSONContent, place: Place): string[] {
  const content = node.content ?? []
  const items = (markerOf: (item: JSONContent, k: number) => [marker: string, column: number]) =>
    content.flatMap((item, k) => {
      const end = k === content.length - 1
      return listItem(item, ...markerOf(item, k), { last: place.last && end, final: true })
    })
  switch (node.type) {
    case 'paragraph':
      return content.length ? textLines(content) : []
    case 'heading': {
      const [head = '', ...more] = textLines(content)
      return [`${'#'.repeat(node.attrs?.level ?? 1)} ${head}`, ...more]
    }
    case 'horizontalRule':
      return [RULE]
    case 'codeBlock': {
      const code = content.map((n) => n.text).join('')
      const fence = [`${FENCE}${node.attrs?.language ?? ''}`, ...(code ? code.split('\n') : [])]
      return node.attrs?.open && place.final ? fence : [...fence, FENCE]
    }
    case 'blockquote': {
      const lines = siblings(content.filter(writes), { last: place.last, final: true }, (prev, next) => prev?.type === next.type)
      return (lines.length ? lines : ['']).map((line) => (line ? `${QUOTE} ${line}` : QUOTE))
    }
    case 'bulletList':
      return items((item) => {
        const [head = ''] = textLines(item.content?.[0]?.content)
        return [head.startsWith('-') ? OTHER_BULLET : BULLET, BULLET.length]
      })
    case 'taskList':
      // What is nested under a task starts under its bullet, not under its box.
      return items((item) => [`${BULLET}[${item.attrs?.checked ? 'x' : ' '}] `, BULLET.length])
    case 'orderedList':
      return items((_, k) => {
        const marker = `${(node.attrs?.start ?? 1) + k}. `
        return [marker, marker.length]
      })
    case TABLE_NODE:
      return table(node)
    default:
      return content.length ? textLines(content) : []
  }
}

/** An empty paragraph is nothing in Markdown. */
const writes = (node: JSONContent) => node.type !== 'paragraph' || !!node.content?.length

/** The lines of one of several blocks. */
function among(nodes: JSONContent[], k: number, place: Place): string[] {
  const node = nodes[k]!
  const end = k === nodes.length - 1
  const lines = block(node, { last: place.last && end, final: place.final && end })
  // A paragraph after a list must stay out of it.
  if (node.type === 'paragraph' && LIST_TYPES.has(nodes[k - 1]?.type ?? '')) lines[0] = lines[0]!.replace(JOINS_THE_ITEM, ' '.repeat(NEST_INDENT - 1))
  return lines
}

/** Blocks one after another, with an empty line where `apart` says they would read as one without it. */
function siblings(nodes: JSONContent[], place: Place, apart: (prev: JSONContent | undefined, next: JSONContent) => boolean): string[] {
  return nodes.flatMap((node, k) => {
    const lines = among(nodes, k, place)
    return k && apart(nodes[k - 1], node) && (node.type === 'paragraph' || node.type === 'blockquote' || LIST_TYPES.has(node.type!)) ? ['', ...lines] : lines
  })
}

export function writeLines(doc: JSONContent): Line[] {
  const nodes = (doc.content ?? []).filter(writes)
  return nodes.flatMap((node, k) => {
    const delimiter = node.type === TABLE_NODE ? DELIMITER_LINE : -1
    const lines: Line[] = among(nodes, k, { last: true, final: true }).map((text, n) => (n === delimiter ? { text, block: k, delimiter: true } : { text, block: k }))
    return k ? [{ text: '', block: k }, ...lines] : lines
  })
}

export const writeMarkdown = (doc: JSONContent): string =>
  writeLines(doc)
    .map((line) => line.text)
    .join('\n')
