import { getSchema, type JSONContent } from '@tiptap/core'
import { EditorState, type Transaction } from '@tiptap/pm/state'
import { describe, expect, it } from 'vitest'
import { MAX_CELLS, MAX_COLUMNS, parseMarkdown } from '../ui/markdown'
import { descriptionExtensions } from './extensions'
import { keepSource } from './keepSource'
import { TABLE_NODE } from './nodeNames'
import { readMarkdown } from './readMarkdown'
import { writeMarkdown } from './writeMarkdown'

const schema = getSchema(descriptionExtensions())
const checked = (md: string) => {
  const doc = schema.nodeFromJSON(readMarkdown(md))
  doc.check()
  return doc
}
const blocks = (md: string) => checked(md).toJSON().content.map((node: JSONContent) => node.type)
/** The words of every cell, row by row, of each table. */
const tables = (md: string) => {
  const found: string[][][] = []
  checked(md).forEach((node) => {
    if (node.type.name === TABLE_NODE) found.push(node.children.map((row) => row.children.map((cell) => cell.textContent)))
  })
  return found
}
const place = (state: EditorState, word: string) => {
  let found = -1
  state.doc.descendants((node, pos) => {
    if (found < 0 && node.isText && node.text!.includes(word)) found = pos + node.text!.indexOf(word)
  })
  if (found < 0) throw new Error(`no "${word}" in the document`)
  return found
}
/** Loads `md`, changes the document and returns what the editor would save. */
const edited = (md: string, change: (state: EditorState) => Transaction) => {
  const state = EditorState.create({ doc: checked(md) })
  const { doc } = state.apply(change(state))
  doc.check()
  return keepSource(md, doc.toJSON())
}
const replace = (word: string, text: string) => (state: EditorState) => state.tr.insertText(text, place(state, word), place(state, word) + word.length)
const sized = (columns: number, rows: number) =>
  [`|${' h |'.repeat(columns)}`, `|${' - |'.repeat(columns)}`, ...Array.from({ length: rows }, () => `|${' x |'.repeat(columns)}`)].join('\n')

const TABLE = '| Plan | Price |\n|:--|--:|\n| Free | 0 |\n| Team | 12 |'

/** Spellings of a table the editor would not choose. */
const ODD: [string, string][] = [
  ['odd spacing', '|Plan|   Price|\n|---|   ---|\n|  Free|0 |'],
  ['no edge pipes', 'Plan | Price\n--- | ---\nFree | 0'],
  ['alignment colons', '| a | b | c | d |\n|:-|-:|:-:|-|\n| 1 | 2 | 3 | 4 |'],
  ['a row with more cells than the header', '| a | b |\n| - | - |\n| 1 | 2 | 3 |\n| 4 | 5 |'],
  ['a row with fewer cells than the header', '| a | b |\n| - | - |\n| 1 |\n2 |'],
  ['an escaped pipe', '| a | b |\n| - | - |\n| x \\| y | `p \\| q` |'],
  ['code with a pipe', '| a | b |\n| - | - |\n| `x | y` | 2 |'],
  ['empty cells', '| a | |\n| - | - |\n|| 2 |\n|  |  |'],
  ['CRLF line ends', '| a | b |\r\n| - | - |\r\n| 1 | 2 |\r\n\r\nafter'],
  ['an indent', '  | a | b |\n  | - | - |\n  | 1 | 2 |'],
  ['one column', '| a |\n| - |\n| 1 |'],
  ['a header alone', '| a | b |\n| - | - |'],
  ['a row that starts like a list no reader knows', 'a | b\n- | -\n+ 1 | 2'],
  ['a table under a line of text', 'Prices:\n| a | b |\n| - | - |\n| 1 | 2 |\nafter'],
  ['a table at the start and one at the end', '| a | b |\n| - | - |\n\nmid\n\n\n| c | d |\n| - | - |\n| 1 | 2 |'],
  ['two tables in a row', '| a | b |\n| - | - |\n| 1 | 2 |\n\n| c | d |\n| - | - |\n| 3 | 4 |'],
  ['a table after a list', '* one\n* two\n| a | b |\n| - | - |\n| 1 | 2 |'],
  ['formatting, links and mentions in cells', '| **a** | *b* |\n| - | - |\n| @{m_1} ZIR-12 | [x](https://example.com/a) https://example.com/b |'],
]

describe('a stored table', () => {
  it('is a table in the editor, header first, with the alignment of each column', () => {
    const [table] = readMarkdown(TABLE).content!
    expect(tables(TABLE)).toEqual([[['Plan', 'Price'], ['Free', '0'], ['Team', '12']]])
    expect(table!.content![0]!.content!.map((cell) => cell.attrs?.align)).toEqual(['left', 'right'])
  })

  it.each(ODD)('with %s is saved byte for byte when nothing in it changed', (_, md) => {
    expect(tables(md).length).toBeGreaterThan(0)
    expect(edited(md, (state) => state.tr)).toBe(md)
    // Another block changed, and the table is still as it was stored.
    const saved = edited(`first\n\n${md}\n\nlast`, (state) => replace('first', 'First')(state).insertText('!', place(state, 'last') + 4))
    expect(saved).toBe(`First\n\n${md}\n\nlast!`)
  })

  it.each(ODD)('with %s reads the same once every line of it is written again', (_, md) => {
    expect(readMarkdown(writeMarkdown(readMarkdown(md)))).toEqual(readMarkdown(md))
  })

  it.each(ODD)('with %s has the cells the reader draws', (_, md) => {
    const drawn = parseMarkdown(md).flatMap((block) => (block.t === 'table' ? [[block.head, ...block.rows].map((row) => row.length)] : []))
    expect(tables(md).map((rows) => rows.map((row) => row.length))).toEqual(drawn)
  })
})

describe('an edit in one cell', () => {
  it.each([
    ['a body cell', '|Plan|   Price|\n|---|:-:|\n|  Free|0 |\n|Team |  12|', 'Free', 'Solo', '|Plan|   Price|\n|---|:-:|\n| Solo | 0 |\n|Team |  12|'],
    ['the header', '|Plan|   Price|\n|---|:-:|\n|  Free|0 |', 'Plan', 'Tier', '| Tier | Price |\n|---|:-:|\n|  Free|0 |'],
    ['a row with no edge pipes', 'a | b\n- | -\n1 | 2\n3 | 4', '1', '9', 'a | b\n- | -\n| 9 | 2 |\n3 | 4'],
    ['a row that starts like a list no reader knows', 'a | b\n- | -\n+ 1 | 2\n3 | 4', '2', '9', 'a | b\n- | -\n| + 1 | 9 |\n3 | 4'],
    ['the row that widens the table', '|a|b|\n|-|-|\n|1|2|3|\n|4|5|', '3', '9', '|a|b|\n|-|-|\n| 1 | 2 | 9 |\n|4|5|'],
    ['a table with CRLF line ends', '|a|b|\r\n|-|-|\r\n|1|2|\r\n|3|4|', '1', '9', '|a|b|\r\n|-|-|\r\n| 9 | 2 |\r\n|3|4|'],
    ['a table straight under a line of text', 'Prices:\n|a|b|\n|-|-|\n|1|2|\nafter', '1', '9', 'Prices:\n|a|b|\n|-|-|\n| 9 | 2 |\nafter'],
  ])('of %s changes only its line', (_, md, word, text, saved) => {
    expect(edited(md, replace(word, text))).toBe(saved)
  })

  it('of the header of a table that a longer row widens changes the header and its delimiter, and no row', () => {
    expect(edited('|a|b|\n|-|-:|\n|1|2|3|\n|4|5|', replace('a', 'x'))).toBe('| x | b |  |\n| --- | --: | --- |\n|1|2|3|\n|4|5|')
  })

  it.each([
    ['a pipe', 'x|y', '| x\\|y | 2 |'],
    ['a pipe after a backslash', 'x\\|y', '| x\\\\|y | 2 |'],
    ['spaces at the edges', ' x ', '| x | 2 |'],
    ['nothing', '', '|  | 2 |'],
  ])('keeps %s', (_, text, row) => {
    const saved = edited('|a|b|\n|-|-|\n|1|2|\n|3|4|', replace('1', text))
    expect(saved).toBe(`|a|b|\n|-|-|\n${row}\n|3|4|`)
    expect(tables(saved)[0]![1]).toEqual([text.trim(), '2'])
  })

  it('keeps a pipe inside code', () => {
    const saved = edited('|a|b|\n|-|-|\n|`x`|2|', (state) => state.tr.insertText('|', place(state, 'x') + 1))
    expect(saved).toBe('|a|b|\n|-|-|\n| `x\\|` | 2 |')
    expect(tables(saved)[0]![1]).toEqual(['x|', '2'])
  })
})

describe('text the readers do not draw as a table', () => {
  it.each([
    ['more columns than the limit', sized(MAX_COLUMNS + 1, 1)],
    ['more cells than the limit', sized(MAX_COLUMNS, MAX_CELLS / MAX_COLUMNS)],
    ['a header and a delimiter of two widths', '| a | b |\n| - |'],
    ['pipes with no delimiter', 'a | b\nc | d'],
    ['a table with no column', '|\n|'],
    ['a table in a quote', '> | a | b |\n> | - | - |\n> | 1 | 2 |'],
    ['a table in a list item', '- one\n\n  | a | b |\n  | - | - |\n  | 1 | 2 |'],
    ['a table with no edge pipes in a list item', '- one\n\n  a | b\n  - | -\n  1 | 2'],
  ])('stays text: %s', (_, md) => {
    expect(tables(md)).toEqual([])
    const saved = edited(`first\n\n${md}`, replace('first', 'First'))
    expect(saved).toBe(`First\n\n${md}`)
  })

  it('counts the cells of all the tables of a text together, those in a list too', () => {
    const half = sized(MAX_COLUMNS, MAX_CELLS / MAX_COLUMNS / 2 - 1)
    expect(blocks(`${half}\n\n${half}\n\n| a |\n| - |`)).toEqual([TABLE_NODE, TABLE_NODE, 'paragraph'])
    const nested = half.replace(/^/gm, '  ')
    expect(blocks(`- one\n\n${nested}\n\n${half}\n\n| a |\n| - |`)).toEqual(['bulletList', TABLE_NODE, 'paragraph'])
  })
})
