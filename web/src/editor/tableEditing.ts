/**
 * Editing a table in its cells. The caret and a selection are in one cell or cover whole tables, never parts of
 * several cells, so that no key and no paste can take a table apart.
 */
import { Extension, isiOS, isMacOS } from '@tiptap/core'
import { GapCursor } from '@tiptap/pm/gapcursor'
import { closeHistory } from '@tiptap/pm/history'
import { Fragment, type Node, type ResolvedPos, Slice } from '@tiptap/pm/model'
import { type Command, type EditorState, Plugin, Selection, type SelectionBookmark, TextSelection, type Transaction } from '@tiptap/pm/state'
import type { Mappable } from '@tiptap/pm/transform'
import { Decoration, DecorationSet, type EditorView } from '@tiptap/pm/view'
import { MAX_CELLS, MAX_COLUMNS } from '../ui/markdown'
import { isBareUrl } from './links'
import { CELL_NODE, HEADER_CELL_NODE, TABLE_NODE } from './nodeNames'
import { readLine, type ReadOptions } from './readMarkdown'
import { type Rows, rowsOf, tableOf } from './tableNodes'

type Cell = { table: Node; /** Where the table starts. */ at: number; row: number; column: number }

const CELLS = new Set([HEADER_CELL_NODE, CELL_NODE])
/** A table is always in the text itself, so a cell is always as deep. */
const TABLE_DEPTH = 1
const ROW_DEPTH = 2
const CELL_DEPTH = 3
export const CURRENT_CELL_CLASS = 'is-current'

export const inCell = ($pos: ResolvedPos) => CELLS.has($pos.parent.type.name)
/** Where something dropped at `pos` goes: the parts of a table between its cells hold no text. */
export const textPlace = (doc: Node, pos: number) => (inTable(doc.resolve(pos)) ? Selection.near(doc.resolve(pos)).from : pos)
const inTable = ($pos: ResolvedPos) => $pos.depth >= TABLE_DEPTH && $pos.node(TABLE_DEPTH).type.name === TABLE_NODE

/** The cell the caret or the selection is in. */
export function cellOf({ selection: { $from, $to } }: EditorState): Cell | null {
  if (!inCell($from) || !$from.sameParent($to)) return null
  return { table: $from.node(TABLE_DEPTH), at: $from.before(TABLE_DEPTH), row: $from.index(TABLE_DEPTH), column: $from.index(ROW_DEPTH) }
}

/** The caret at the end of a cell's words. */
function into(tr: Transaction, at: number, row: number, column: number): Transaction {
  const table = tr.doc.nodeAt(at)!
  let end = at + 1
  for (const above of table.children.slice(0, row)) end += above.nodeSize
  for (const cell of table.child(row).children.slice(0, column + 1)) end += cell.nodeSize
  return tr.setSelection(TextSelection.create(tr.doc, end)).scrollIntoView()
}

const sizeOf = (rows: Rows) => rows.length * rows[0]!.length

/** Whether the readers still draw the text's tables once one has these rows. */
function drawn(doc: Node, table: Node, rows: Rows): boolean {
  const before = sizeOf(rowsOf(table))
  if (sizeOf(rows) <= before) return true
  const all = doc.children.filter((node) => node.type === table.type).reduce((sum, node) => sum + sizeOf(rowsOf(node)), 0)
  return rows[0]!.length <= MAX_COLUMNS && all - before + sizeOf(rows) <= MAX_CELLS
}

type Change = { rows: Rows; row: number; column: number }

/** A command that gives the caret's table other rows and puts the caret in one of its cells. Each is an undo of its own. */
const changing =
  (change: (rows: Rows, cell: Cell, empty: Node) => Change | null): Command =>
  (state, dispatch) => {
    const cell = cellOf(state)
    const next = cell && change(rowsOf(cell.table), cell, state.schema.nodes[CELL_NODE]!.create())
    if (!next || !drawn(state.doc, cell.table, next.rows)) return false
    dispatch?.(into(closeHistory(state.tr.replaceWith(cell.at, cell.at + cell.table.nodeSize, tableOf(state.schema, next.rows))), cell.at, next.row, next.column))
    return true
  }

const without = <T>(list: readonly T[], at: number) => [...list.slice(0, at), ...list.slice(at + 1)]
const withAfter = <T>(list: readonly T[], at: number, added: T) => [...list.slice(0, at + 1), added, ...list.slice(at + 1)]
const rowAfter = (rows: Rows, row: number, column: number): Change => ({ rows: withAfter(rows, row, []), row: row + 1, column })

export const rowBelow = changing((rows, { row, column }) => rowAfter(rows, row, column))
export const columnRight = changing((rows, { row, column }, empty) => ({ rows: rows.map((cells) => withAfter(cells, column, empty)), row, column: column + 1 }))
export const deleteRow = changing((rows, { row, column }) => (row ? { rows: without(rows, row), row: Math.min(row, rows.length - 2), column } : null))
export const deleteColumn = changing((rows, { row, column }) => {
  const width = rows[0]!.length
  return width > 1 ? { rows: rows.map((cells) => without(cells, column)), row, column: Math.min(column, width - 2) } : null
})
const rowAtTheEnd = changing((rows, { row }) => rowAfter(rows, row, 0))

/** To the cell `step` further in reading order, with a new row after the last one. */
const toCell =
  (step: 1 | -1): Command =>
  (state, dispatch) => {
    const cell = cellOf(state)
    if (!cell) return false
    const rows = rowsOf(cell.table)
    const width = rows[0]!.length
    const next = cell.row * width + cell.column + step
    if (next < 0) return false
    if (next === sizeOf(rows)) return rowAtTheEnd(state, dispatch)
    dispatch?.(into(state.tr, cell.at, Math.floor(next / width), next % width))
    return true
  }

const toRowBelow: Command = (state, dispatch) => {
  const cell = cellOf(state)
  if (!cell) return false
  if (cell.row === cell.table.childCount - 1) return rowBelow(state, dispatch)
  dispatch?.(into(state.tr, cell.at, cell.row + 1, cell.column))
  return true
}

/** The caret in the block that starts at `at`, or in a new paragraph there when that is a table or nothing. */
function writeAt(tr: Transaction, at: number): Transaction {
  const next = tr.doc.nodeAt(at)
  if (!next || next.type.name === TABLE_NODE) tr.insert(at, tr.doc.type.schema.nodes.paragraph!.create())
  return tr.setSelection(Selection.near(tr.doc.resolve(at), 1)).scrollIntoView()
}

const leave: Command = (state, dispatch) => {
  const cell = cellOf(state)
  if (!cell) return false
  dispatch?.(writeAt(state.tr, cell.at + cell.table.nodeSize))
  return true
}

/** An arrow at the edge of a table with no text beyond it: the caret goes to the gap, where typing starts a paragraph. */
const toGap =
  (down: boolean): Command =>
  (state, dispatch) => {
    const cell = cellOf(state)
    if (!cell || cell.row !== (down ? cell.table.childCount - 1 : 0)) return false
    const $gap = state.doc.resolve(down ? cell.at + cell.table.nodeSize : cell.at)
    const beyond = down ? $gap.nodeAfter : $gap.nodeBefore
    if (beyond && beyond.type !== cell.table.type) return false
    dispatch?.(state.tr.setSelection(new GapCursor($gap)).scrollIntoView())
    return true
  }

/** An empty table goes, and leaves a place to write. */
const removeEmpty: Command = (state, dispatch) => {
  const cell = cellOf(state)
  if (!cell || !rowsOf(cell.table).flat().every(({ content }) => !content.size)) return false
  const tr = state.tr.replaceWith(cell.at, cell.at + cell.table.nodeSize, state.schema.nodes.paragraph!.create())
  dispatch?.(tr.setSelection(TextSelection.create(tr.doc, cell.at + 1)).scrollIntoView())
  return true
}

const APPLE = isMacOS() || isiOS()
/** The keys that delete, with the ones a Mac adds. */
const erases = ({ key, ctrlKey, altKey }: KeyboardEvent): 'back' | 'forward' | null => {
  if (key === 'Backspace' || (APPLE && ctrlKey && key === 'h')) return 'back'
  return key === 'Delete' || (APPLE && (ctrlKey || altKey) && key === 'd') ? 'forward' : null
}

function onKey(view: EditorView, event: KeyboardEvent): boolean {
  const { state, dispatch } = view
  if (!cellOf(state)) return false
  const { $from, empty } = state.selection
  const chord = event.ctrlKey || event.metaKey || event.altKey

  const erased = erases(event)
  if (erased) {
    if (!empty || $from.parentOffset !== (erased === 'back' ? 0 : $from.parent.content.size)) return false
    // At its edge a cell has nothing to join.
    if (erased === 'back') removeEmpty(state, dispatch)
    return true
  }
  switch (event.key) {
    case 'Tab':
      if (chord) return false
      toCell(event.shiftKey ? -1 : 1)(state, dispatch)
      return true
    case 'Enter':
      // With another key it would break the line, and a cell has one.
      if (!chord && !event.shiftKey) toRowBelow(state, dispatch)
      return true
    case 'Escape':
      // The page would close what the editor is in.
      event.stopPropagation()
      return leave(state, dispatch)
    case 'ArrowUp':
    case 'ArrowDown': {
      const down = event.key === 'ArrowDown'
      return !chord && !event.shiftKey && empty && toGap(down)(state) && view.endOfTextblock(down ? 'down' : 'up') && toGap(down)(state, dispatch)
    }
    default:
      return false
  }
}

/** A selection from text over whole tables: the end at a table is beside it, between two blocks. */
class OverTables extends Selection {
  map(doc: Node, mapping: Mappable): Selection {
    return this.mark(mapping.map(this.anchor), mapping.map(this.head)).resolve(doc)
  }
  eq(other: Selection) {
    return other instanceof OverTables && other.anchor === this.anchor && other.head === this.head
  }
  toJSON() {
    return { type: 'text', anchor: this.anchor, head: this.head }
  }
  override getBookmark() {
    return this.mark(this.anchor, this.head)
  }
  private mark(anchor: number, head: number): SelectionBookmark {
    return {
      map: (mapping) => this.mark(mapping.map(anchor), mapping.map(head)),
      resolve: (doc) => {
        const [$anchor, $head] = [doc.resolve(anchor), doc.resolve(head)]
        return $head.depth || anchor === head ? TextSelection.between($anchor, $head) : new OverTables($anchor, $head)
      },
    }
  }
}

/** What a selection becomes when it goes from one cell to elsewhere, or from text into a table. Null when it may stay. */
function kept({ $anchor, $head }: Selection): Selection | null {
  if ($anchor.sameParent($head)) return null
  const down = $head.pos > $anchor.pos
  const { doc } = $anchor
  if (inCell($anchor)) return TextSelection.create(doc, $anchor.pos, down ? $anchor.end() : $anchor.start())
  if (inCell($head)) return new OverTables($anchor, doc.resolve(down ? $head.after(TABLE_DEPTH) : $head.before(TABLE_DEPTH)))
  return null
}

/** Gives every row of every table a cell for each column, aligned as its header is: a paste may bring other rows. */
function level(tr: Transaction): Transaction {
  tr.doc.forEach((table, at) => {
    if (table.type.name !== TABLE_NODE) return
    const rows = rowsOf(table)
    const width = Math.max(...rows.map((row) => row.length))
    const from = tr.mapping.maps.length
    const moved = (pos: number) => tr.mapping.slice(from).map(pos)
    table.forEach((row, offset, k) => {
      const start = at + 1 + offset
      row.forEach((cell, along, column) => {
        const { align } = rows[0]![column]?.attrs ?? { align: null }
        if (cell.attrs.align !== align) tr.setNodeAttribute(moved(start + 1 + along), 'align', align)
      })
      const type = tr.doc.type.schema.nodes[k ? CELL_NODE : HEADER_CELL_NODE]!
      const missing = Array.from({ length: width - row.childCount }, (_, n) => type.create({ align: rows[0]![row.childCount + n]?.attrs.align ?? null }))
      if (missing.length) tr.insert(moved(start + row.nodeSize - 1), missing)
    })
  })
  return tr
}

const LINE_BREAKS = /\s*[\r\n]+\s*/

/** What was copied, on one line: a space parts its blocks. */
function onOneLine(content: Fragment): Fragment {
  const out: Node[] = []
  content.descendants((node) => {
    const { schema } = node.type
    if (node.isBlock) {
      if (node.isTextblock && node.content.size && out.length) out.push(schema.text(' '))
      return true
    }
    if (node.isText) out.push(schema.text(node.text!.split(LINE_BREAKS).join(' '), node.marks))
    else out.push(node.type === schema.linebreakReplacement || node.type.name === 'hardBreak' ? schema.text(' ') : node)
    return false
  })
  return Fragment.from(out)
}

function onPaste(view: EditorView, { clipboardData }: ClipboardEvent, slice: Slice, options: ReadOptions): boolean {
  const { state } = view
  if (!cellOf(state)) return false
  const { from, to, empty } = state.selection
  const text = clipboardData?.getData('text/plain') ?? ''
  // That makes a link of the selected words.
  if (isBareUrl(text) && !empty) return false
  const line = clipboardData?.getData('text/html') || !text
    ? onOneLine(slice.content)
    : Fragment.fromJSON(state.schema, readLine(text.trim().split(LINE_BREAKS).join(' '), options))
  // Nothing a cell can hold: the selected words stay.
  if (line.size) view.dispatch(state.tr.replaceWith(from, to, line).scrollIntoView())
  return true
}

function onDrop(view: EditorView, event: DragEvent, slice: Slice, moved: boolean): boolean {
  const { state } = view
  const hit = view.posAtCoords({ left: event.clientX, top: event.clientY })
  if (!hit || !inTable(state.doc.resolve(hit.pos)) || !slice.size) return false
  event.preventDefault()
  const at = textPlace(state.doc, hit.pos)
  const line = onOneLine(slice.content)
  if (!line.size) return true
  // Onto itself.
  if (moved && at >= state.selection.from && at <= state.selection.to) return true
  const tr = moved ? state.tr.deleteSelection() : state.tr
  view.dispatch(tr.insert(tr.mapping.map(at), line))
  return true
}

/** The words of one cell are copied as text, not as a table of one cell. */
function asText(slice: Slice): Slice {
  if (slice.openStart < CELL_DEPTH || slice.openEnd < CELL_DEPTH || slice.content.firstChild?.type.name !== TABLE_NODE) return slice
  const cell = slice.content.firstChild.firstChild!.firstChild!
  return new Slice(Fragment.from(cell.type.schema.nodes.paragraph!.create(null, cell.content)), 1, 1)
}

/** A phone's keyboard sends no key: what it deletes or types over a table is applied here, not left to the browser. */
function onInput(view: EditorView, event: InputEvent): boolean {
  if (!(view.state.selection instanceof OverTables)) return false
  const { tr } = view.state
  if (event.inputType.startsWith('delete')) tr.deleteSelection()
  else if (event.inputType === 'insertText' && event.data) tr.insertText(event.data)
  else return false
  event.preventDefault()
  view.dispatch(tr.scrollIntoView())
  return true
}

/** A press in the empty space under a table that ends the text starts a paragraph there: a phone has no Escape. */
function onPress(view: EditorView, event: MouseEvent): boolean {
  const { lastChild } = view.state.doc
  if (event.target !== view.dom || lastChild?.type.name !== TABLE_NODE || !view.editable) return false
  if (event.clientY < view.dom.lastElementChild!.getBoundingClientRect().bottom) return false
  event.preventDefault()
  view.dispatch(writeAt(view.state.tr, view.state.doc.content.size))
  view.focus()
  return true
}

export const TableEditing = Extension.create<ReadOptions>({
  name: 'tableEditing',
  // Before the keys of every block, which would act on the cell.
  priority: 1000,
  addProseMirrorPlugins() {
    const { options } = this
    return [
      new Plugin({
        props: {
          handleKeyDown: onKey,
          handlePaste: (view, event, slice) => onPaste(view, event, slice, options),
          handleDrop: onDrop,
          handleDOMEvents: { beforeinput: onInput, mousedown: onPress },
          transformCopied: asText,
          decorations: (state) => {
            const { $from } = state.selection
            return cellOf(state) ? DecorationSet.create(state.doc, [Decoration.node($from.before(), $from.after(), { class: CURRENT_CELL_CLASS })]) : null
          },
        },
        appendTransaction: (transactions, _, state) => {
          const tr = transactions.some((t) => t.docChanged) ? level(state.tr) : state.tr
          const selection = state.selection instanceof TextSelection ? kept(tr.selection) : null
          if (selection) tr.setSelection(selection)
          return tr.docChanged || selection ? tr : null
        },
      }),
    ]
  },
})
