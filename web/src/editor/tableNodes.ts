import { mergeAttributes, Node, type Range } from '@tiptap/core'
import { DOMParser as ProseMirrorParser, Fragment, type Node as ProseMirrorNode, type Schema } from '@tiptap/pm/model'
import { type Align, MAX_CELLS, MAX_COLUMNS } from '../ui/markdown'
import { CELL_NODE, FILE_NODE, FILE_UPLOAD_NODE, HEADER_CELL_NODE, ISSUE_NODE, MENTION_NODE, TABLE_HEAD_NODE, TABLE_NODE, TABLE_ROW_NODE } from './nodeNames'
import { writeMarkdown } from './writeMarkdown'

const ALIGNS: Align[] = ['left', 'center', 'right']
/** One line of text: everything a line can hold but its break. */
const ONE_LINE = `(text | ${[MENTION_NODE, ISSUE_NODE, FILE_NODE, FILE_UPLOAD_NODE].join(' | ')})*`

/** The cells of a table, the header's row first. */
export type Rows = (readonly ProseMirrorNode[])[]

export const rowsOf = (table: ProseMirrorNode): Rows => table.children.map((row) => row.children)

/** A table of these cells: every row as long as the longest, and every column aligned as its header is. */
export function tableOf(schema: Schema, rows: Rows): ProseMirrorNode {
  const { nodes } = schema
  const width = Math.max(...rows.map((row) => row.length))
  const aligns = Array.from({ length: width }, (_, column): Align => rows[0]![column]?.attrs.align ?? null)
  return nodes[TABLE_NODE]!.create(
    null,
    rows.map((row, k) => {
      const [line, cell] = k ? [TABLE_ROW_NODE, CELL_NODE] : [TABLE_HEAD_NODE, HEADER_CELL_NODE]
      return nodes[line]!.create(
        null,
        aligns.map((align, column) => nodes[cell]!.create({ align }, row[column]?.content)),
      )
    }),
  )
}

/** The cells of a table of a web page, with an empty one for each further column or row that one spans. */
function gridOf(table: HTMLTableElement): (HTMLTableCellElement | null)[][] {
  const grid: (HTMLTableCellElement | null)[][] = Array.from(table.rows, () => [])
  Array.from(table.rows).forEach((row, k) => {
    let column = 0
    for (const cell of row.cells) {
      while (grid[k]![column] !== undefined) column++
      for (let down = k; down < Math.min(grid.length, k + cell.rowSpan); down++)
        for (let across = column; across < Math.min(MAX_COLUMNS + 1, column + cell.colSpan); across++) grid[down]![across] = null
      grid[k]![column] = cell
    }
  })
  return grid
}

const fits = (grid: unknown[][]) => {
  const width = Math.max(0, ...grid.map((row) => row.length))
  return width > 0 && width <= MAX_COLUMNS && width * grid.length <= MAX_CELLS
}

const BLOCKS = 'address,article,blockquote,dd,div,dl,dt,h1,h2,h3,h4,h5,h6,hr,li,ol,p,pre,section,table,tr,ul'

/** What a cell of a web page says, on one line: its blocks and line breaks are parted by a space. */
function lineOf(cell: HTMLElement, schema: Schema): Fragment {
  const copy = cell.cloneNode(true) as HTMLElement
  copy.querySelectorAll('br').forEach((br) => br.replaceWith(' '))
  copy.querySelectorAll(BLOCKS).forEach((block) => block.after(' '))
  return ProseMirrorParser.fromSchema(schema).parse(copy, { topNode: schema.nodes[CELL_NODE]!.create() }).content
}

const alignOf = (cell: HTMLElement): Align => ALIGNS.find((align) => align === (cell.style.textAlign || cell.getAttribute('align'))) ?? null

const cell = (name: string, tag: string) =>
  Node.create({
    name,
    content: ONE_LINE,
    isolating: true,
    addAttributes: () => ({ align: { default: null, rendered: false } }),
    // The inner box is the reader's: it caps how wide a column grows.
    renderHTML: ({ node, HTMLAttributes }) => [tag, mergeAttributes(HTMLAttributes, node.attrs.align ? { style: `text-align:${node.attrs.align}` } : {}), ['div', 0]],
  })

const row = (name: string, cells: string) =>
  Node.create({
    name,
    content: `${cells}+`,
    allowGapCursor: false,
    renderHTML: () => ['tr', 0],
  })

/** A table is in no group, so that only the text itself holds one: in a list item or a quote the readers show it as text. */
const Table = Node.create({
  name: TABLE_NODE,
  content: `${TABLE_HEAD_NODE} ${TABLE_ROW_NODE}*`,
  isolating: true,
  parseHTML: () => [
    {
      tag: 'table',
      getAttrs: (dom) => (fits(gridOf(dom as HTMLTableElement)) ? null : false),
      getContent: (dom, schema) => {
        const cells = gridOf(dom as HTMLTableElement).map((line) =>
          line.map((from) => (from ? schema.nodes[CELL_NODE]!.create({ align: alignOf(from) }, lineOf(from, schema)) : schema.nodes[CELL_NODE]!.create())),
        )
        return tableOf(schema, cells).content
      },
    },
  ],
  renderHTML: () => ['div', { class: 'md-table' }, ['table', ['tbody', 0]]],
  // What a copy says where only plain text goes.
  renderText: (props) => {
    // The input rules ask with no range, for all of it.
    const { node, pos, range } = props as typeof props & { range?: Range }
    const from = range ? range.from - pos - 1 : 0
    return range && from > 0 ? node.textBetween(from, Math.min(range.to - pos - 1, node.content.size)) : writeMarkdown({ type: 'doc', content: [node.toJSON()] })
  },
})

const Doc = Node.create({
  name: 'doc',
  topNode: true,
  content: `(block | ${TABLE_NODE})+`,
})

export const tableNodes = [
  Doc,
  Table,
  row(TABLE_HEAD_NODE, HEADER_CELL_NODE),
  row(TABLE_ROW_NODE, CELL_NODE),
  cell(HEADER_CELL_NODE, 'th'),
  cell(CELL_NODE, 'td'),
]
