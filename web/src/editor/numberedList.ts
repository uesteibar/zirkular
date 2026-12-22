import type { MarkdownTokenizer } from '@tiptap/core'

/** A line indented this much further than an item's marker belongs to the item, as in the reader's `markdown.ts`. */
const NEST_INDENT = 2
const TAB = '    '

const MARKER = /^( *)(\d{1,9})[.)][ \t]+(.*)$/
const BLOCK_START = /^(?:[-*+][ \t]|\d{1,9}[.)][ \t]|#{1,6}(?:\s|$)|```|~~~|>|(?:(?:_[ \t]*){3,}|(?:\*[ \t]*){3,})$)/

const spaced = (line: string) => line.replace(/^[ \t]+/, (blanks) => blanks.replaceAll('\t', TAB))
const indentOf = (line: string) => line.length - line.trimStart().length

/**
 * A list numbered in digits. Tiptap's reader strips a nested line one column short and ends an item at any numbered
 * line, however deep, which moves what is nested under a step to another item.
 */
export const tokenizeNumberedList: MarkdownTokenizer['tokenize'] = (src, _tokens, lexer) => {
  const source = src.split('\n')
  const lines = source.map(spaced)
  const first = MARKER.exec(lines[0]!)
  if (!first) return undefined
  const base = first[1]!.length
  const items = []
  let at = 0
  while (at < lines.length) {
    const marker = MARKER.exec(lines[at]!)
    if (!marker || marker[1]!.length < base) break
    const inside = marker[1]!.length + NEST_INDENT
    const text = [marker[3]!]
    const body: string[] = []
    let end = at + 1
    for (; end < lines.length; end++) {
      const line = lines[end]!
      const blank = !line.trim()
      if (blank || indentOf(line) >= inside) body.push(line)
      // Text right under the item's own text goes on with it, indented or not.
      else if (!body.length && !BLOCK_START.test(line.trimStart())) text.push(line)
      else break
    }
    const depth = indentOf(body.find((line) => line.trim()) ?? '')
    const nested = body.map((line) => line.slice(Math.min(depth, indentOf(line))))
    while (nested.length && nested[0]!.trim() && !BLOCK_START.test(nested[0]!)) text.push(nested.shift()!)
    const own = text.join('\n').trim()
    const under = nested.join('\n').trim()
    items.push({
      type: 'list_item',
      raw: source.slice(at, end).join('\n'),
      tokens: [
        ...(own ? [{ type: 'paragraph', raw: own, tokens: lexer.inlineTokens(own) }] : []),
        ...(under ? lexer.blockTokens(under) : []),
      ],
    })
    at = end
  }
  return { type: 'list', ordered: true, start: Number(first[2]), items, raw: source.slice(0, at).join('\n') }
}
