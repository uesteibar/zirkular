/**
 * Stored Markdown to the editor's document, line by line as the reader in `ui/markdown.ts` reads it: what the reader
 * draws as typed is text here too, so no input holds something the schema has no place for.
 */
import type { JSONContent } from '@tiptap/core'
import { fileIdOfUrl } from '../replica/files'
import {
  type Budget,
  BULLET,
  EMPTY_ITEM,
  FENCE,
  HEADING,
  INLINE,
  itemBody,
  MAX_CELLS,
  NUMBERED,
  QUOTE,
  RULE,
  SAFE_HREF,
  tableAt,
  type TableLines,
  TASK,
  trimUrl,
} from '../ui/markdown'
import { CELL_NODE, FILE_NODE, HEADER_CELL_NODE, ISSUE_NODE, MENTION_NODE, TABLE_HEAD_NODE, TABLE_NODE, TABLE_ROW_NODE } from './nodeNames'

export type ReadOptions = {
  /** Whether a key like ZIR-12 names an issue: only those become mentions. Everything counts by default. */
  knownIssue?: (key: string) => boolean
}

type Mark = NonNullable<JSONContent['marks']>[number]
/** `nested`: in a list item, where a table is text. It still spends the `budget`, as it does in the reader. */
type Inside = { marks: Mark[]; inLink: boolean; knownIssue: (key: string) => boolean; budget: Budget; nested: boolean }

const LINE_BREAK = /\r\n?|\n/
const NUMBER = /\d+/

const text = (value: string, marks: Mark[]): JSONContent => (marks.length ? { type: 'text', text: value, marks } : { type: 'text', text: value })
const atom = (type: string, attrs: Record<string, string>, marks: Mark[]): JSONContent => (marks.length ? { type, attrs, marks } : { type, attrs })
/** Marks in one order, so that two spellings of the same look read as the same document. */
const withMark = (inside: Inside, mark: Mark): Inside => ({
  ...inside,
  marks: [...inside.marks.filter((m) => m.type !== mark.type), mark].sort((a, b) => a.type.localeCompare(b.type)),
})
const paragraph = (content: JSONContent[]): JSONContent => (content.length ? { type: 'paragraph', content } : { type: 'paragraph' })

/** Neighbouring text with the same marks is one node, as the editor keeps it. */
function joined(nodes: JSONContent[]): JSONContent[] {
  const out: JSONContent[] = []
  for (const node of nodes) {
    const last = out[out.length - 1]
    if (node.type === 'text' && last?.type === 'text' && JSON.stringify(node.marks) === JSON.stringify(last.marks)) last.text += node.text!
    else out.push(node)
  }
  return out
}

function inline(src: string, inside: Inside): JSONContent[] {
  const out: JSONContent[] = []
  const plain = (value: string) => value && out.push(text(value, inside.marks))
  let rest = src
  while (rest) {
    const m = INLINE.exec(rest)
    if (!m) break
    plain(rest.slice(0, m.index))
    const [whole, mention, code, bold, italic, label, href, issue, alt, image, address] = m
    let consumed = whole.length
    if (mention !== undefined) out.push(atom(MENTION_NODE, { id: mention }, inside.marks))
    else if (code !== undefined) out.push(text(code, withMark(inside, { type: 'code' }).marks))
    else if (bold !== undefined) out.push(...inline(bold, withMark(inside, { type: 'bold' })))
    else if (italic !== undefined) out.push(...inline(italic, withMark(inside, { type: 'italic' })))
    else if (issue !== undefined && !inside.inLink && inside.knownIssue(issue)) out.push(atom(ISSUE_NODE, { key: issue }, inside.marks))
    // Only a file of the issue is shown in the editor; a picture from anywhere else is the text it was.
    else if (image !== undefined && fileIdOfUrl(image)) out.push(atom(FILE_NODE, { src: image, alt: alt! }, inside.marks))
    else if (address !== undefined && !inside.inLink) {
      const url = trimUrl(address)
      consumed = url.length
      if (SAFE_HREF.test(url)) out.push(text(url, withMark(inside, { type: 'link', attrs: { href: url } }).marks))
      else plain(url)
    } else if (href !== undefined && SAFE_HREF.test(href)) {
      out.push(...inline(label!, { ...withMark(inside, { type: 'link', attrs: { href } }), inLink: true }))
    } else plain(whole)
    rest = rest.slice(m.index + consumed)
  }
  plain(rest)
  return joined(out)
}

/** Lines of one paragraph, joined by hard breaks. */
const lines = (src: string[], inside: Inside): JSONContent[] =>
  joined(src.flatMap((line, k) => (k ? [{ type: 'hardBreak' }, ...inline(line, inside)] : inline(line, inside))))

/** A list item: its own paragraph first, then what is nested under it. */
function item(input: string[], at: number, own: string, inside: Inside): { content: JSONContent[]; end: number } {
  const children = own === EMPTY_ITEM ? [] : inline(own, inside)
  const { body, end } = itemBody(input, at)
  const nested = body.length ? blocks(body, { ...inside, nested: true }) : []
  // A line of text right under the marker's line goes on with the item's own text.
  if (body[0] && nested[0]?.type === 'paragraph') children.push({ type: 'hardBreak' }, ...(nested.shift()!.content ?? []))
  return { content: [paragraph(joined(children)), ...nested], end }
}

/** A quote's lines; a single empty line between two others parts two paragraphs. */
function quote(body: string[], inside: Inside): JSONContent {
  const parts: string[][] = [[]]
  body.forEach((line, k) => {
    if (!line && body[k - 1] && body[k + 1]) parts.push([])
    else parts[parts.length - 1]!.push(line)
  })
  return { type: 'blockquote', content: parts.map((part) => paragraph(lines(part, inside))) }
}

function table({ align, rows }: TableLines, inside: Inside): JSONContent {
  return {
    type: TABLE_NODE,
    content: rows.map((row, k) => ({
      type: k ? TABLE_ROW_NODE : TABLE_HEAD_NODE,
      content: row.map((cell, column) => {
        const content = inline(cell, inside)
        return { type: k ? CELL_NODE : HEADER_CELL_NODE, attrs: { align: align[column] }, ...(content.length ? { content } : {}) }
      }),
    })),
  }
}

function blocks(input: string[], inside: Inside): JSONContent[] {
  const out: JSONContent[] = []
  let para: string[] = []
  const flush = () => {
    if (para.length) out.push(paragraph(lines(para, inside)))
    para = []
  }

  for (let k = 0; k < input.length; k++) {
    const line = input[k]!
    if (line.trim().startsWith(FENCE)) {
      flush()
      const info = line.trim().slice(FENCE.length).trim()
      const body: string[] = []
      for (k++; k < input.length && !input[k]!.trim().startsWith(FENCE); k++) body.push(input[k]!)
      const code = body.join('\n')
      out.push({
        type: 'codeBlock',
        attrs: { language: info || null, open: k >= input.length },
        ...(code ? { content: [{ type: 'text', text: code }] } : {}),
      })
      continue
    }
    if (!line.trim()) {
      flush()
      continue
    }
    if (RULE.test(line)) {
      flush()
      out.push({ type: 'horizontalRule' })
      continue
    }
    const heading = HEADING.exec(line)
    if (heading) {
      flush()
      const content = inline(heading[2]!, inside)
      out.push({ type: 'heading', attrs: { level: heading[1]!.length }, ...(content.length ? { content } : {}) })
      continue
    }
    if (TASK.test(line)) {
      flush()
      const items: JSONContent[] = []
      for (; k < input.length && TASK.test(input[k]!); k++) {
        const [, box, own] = TASK.exec(input[k]!)!
        const { content, end } = item(input, k, own!, inside)
        items.push({ type: 'taskItem', attrs: { checked: box !== ' ' }, content })
        k = end
      }
      k--
      out.push({ type: 'taskList', content: items })
      continue
    }
    const list = BULLET.test(line) ? BULLET : NUMBERED.test(line) ? NUMBERED : null
    if (list) {
      flush()
      const start = list === NUMBERED ? Number(NUMBER.exec(line)![0]) : null
      const items: JSONContent[] = []
      for (; k < input.length && list.test(input[k]!) && !TASK.test(input[k]!); k++) {
        const { content, end } = item(input, k, list.exec(input[k]!)![1]!, inside)
        items.push({ type: 'listItem', content })
        k = end
      }
      k--
      out.push(start === null ? { type: 'bulletList', content: items } : { type: 'orderedList', attrs: { start }, content: items })
      continue
    }
    if (QUOTE.test(line)) {
      flush()
      const body: string[] = []
      for (; k < input.length && QUOTE.test(input[k]!); k++) body.push(QUOTE.exec(input[k]!)![1]!)
      k--
      out.push(quote(body, inside))
      continue
    }
    const found = tableAt(input, k, inside.budget)
    if (found?.lines && !inside.nested) {
      flush()
      out.push(table(found.lines, inside))
      k = found.end
      continue
    }
    // A table that stays text is taken whole, so no later line of it starts a list or a smaller table.
    if (found) while (k < found.end) para.push(input[k++]!)
    para.push(input[k]!)
  }
  flush()
  return out
}

const everyKey = () => true
const outside = ({ knownIssue = everyKey }: ReadOptions): Inside => ({ marks: [], inLink: false, knownIssue, budget: { cells: MAX_CELLS }, nested: false })

/** One line of text with no blocks in it, as a cell holds. */
export const readLine = (src: string, options: ReadOptions = {}): JSONContent[] => inline(src, outside(options))

export function readMarkdown(src: string, options: ReadOptions = {}): JSONContent {
  const content = blocks(src.split(LINE_BREAK), outside(options))
  return { type: 'doc', content: content.length ? content : [{ type: 'paragraph' }] }
}
