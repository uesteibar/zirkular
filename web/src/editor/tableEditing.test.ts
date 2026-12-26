// @vitest-environment jsdom
import { Editor } from '@tiptap/core'
import { NodeSelection, TextSelection } from '@tiptap/pm/state'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { MAX_CELLS, MAX_COLUMNS } from '../ui/markdown'
import { menuSig } from '../ui/menu'
import { descriptionExtensions } from './extensions'
import { keepSource } from './keepSource'
import { TABLE_NODE } from './nodeNames'
import { readMarkdown } from './readMarkdown'
import { columnRight, deleteColumn, deleteRow, rowBelow, textPlace } from './tableEditing'
import { closeTriggerMenu, trackTriggers } from './triggerMenu'

const TABLE = '| a | b |\n| :-- | --: |\n| 1 | 2 |\n| 3 | 4 |'
const EMPTY = '|  |  |\n| --- | --- |\n|  |  |'

const page = document.body
const open: Editor[] = []
afterEach(() => {
  open.splice(0).forEach((editor) => editor.destroy())
  page.innerHTML = ''
})

const place = (editor: Editor, word: string) => {
  let found = -1
  editor.state.doc.descendants((node, pos) => {
    if (found < 0 && node.isText && node.text!.includes(word)) found = pos + node.text!.indexOf(word)
  })
  if (found < 0) throw new Error(`no "${word}" in the document`)
  return found
}
/** An editor on `md` with the caret after `word`, or in the first cell. */
const editing = (md: string, word?: string) => {
  const editor = new Editor({
    element: page.appendChild(document.createElement('div')),
    extensions: descriptionExtensions(),
    content: readMarkdown(md),
    // Nothing has a place on the page here.
    editorProps: { handleScrollToSelection: () => true },
  })
  open.push(editor)
  const at = word === undefined ? TextSelection.atStart(editor.state.doc).from : place(editor, word) + word.length
  editor.view.dispatch(editor.state.tr.setSelection(TextSelection.create(editor.state.doc, at)))
  return { editor, saved: () => keepSource(md, editor.getJSON()) }
}
const press = (editor: Editor, key: string, held: KeyboardEventInit = {}) => {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...held })
  editor.view.dom.dispatchEvent(event)
  editor.state.doc.check()
  return event
}
/** As a person types: one character at a time, through the editor's input rules. */
const type = (editor: Editor, text: string) => {
  for (const char of text) {
    const { from, to } = editor.state.selection
    const plain = () => editor.state.tr.insertText(char, from, to)
    if (!editor.view.someProp('handleTextInput', (handle) => handle(editor.view, from, to, char, plain))) editor.view.dispatch(plain())
  }
  editor.state.doc.check()
}
const paste = (editor: Editor, data: Record<string, string>) => {
  const clipboardData = { getData: (kind: string) => data[kind] ?? '', files: [] }
  editor.view.dom.dispatchEvent(Object.assign(new Event('paste', { bubbles: true, cancelable: true }), { clipboardData }))
  editor.state.doc.check()
}
/** Selects from one place to another, backwards too. */
const draw = (editor: Editor, from: number, to: number) => editor.view.dispatch(editor.state.tr.setSelection(TextSelection.create(editor.state.doc, from, to)))
/** The row and column the caret is in, and what is before it in its cell. */
const caret = (editor: Editor) => {
  const { $from, empty } = editor.state.selection
  if ($from.depth < 3 || !empty) return null
  return [$from.index(1), $from.index(2), $from.parent.textBetween(0, $from.parentOffset)]
}
const blocks = (editor: Editor) => editor.state.doc.children.map((node) => node.type.name)

describe('keys in a table', () => {
  it.each([
    ['Tab', 'a', [0, 1, 'b']],
    ['Tab', 'b', [1, 0, '1']],
    ['Enter', 'b', [1, 1, '2']],
  ])('%s after "%s" goes to the end of the next cell and changes nothing', (key, from, to) => {
    const { editor, saved } = editing(TABLE, from)
    press(editor, key)
    expect(caret(editor)).toEqual(to)
    expect(saved()).toBe(TABLE)
  })

  it.each([
    ['Tab', [3, 0, '']],
    ['Enter', [3, 1, '']],
  ])('%s in the last row adds an empty one', (key, to) => {
    const { editor, saved } = editing(TABLE, '4')
    press(editor, key)
    expect(caret(editor)).toEqual(to)
    expect(saved()).toBe(`${TABLE}\n|  |  |`)
  })

  it('Shift+Tab goes back, and stays in the first cell', () => {
    const { editor } = editing(TABLE, '1')
    press(editor, 'Tab', { shiftKey: true })
    expect(caret(editor)).toEqual([0, 1, 'b'])
    press(editor, 'Tab', { shiftKey: true })
    expect(press(editor, 'Tab', { shiftKey: true }).defaultPrevented).toBe(true)
    expect(caret(editor)).toEqual([0, 0, 'a'])
  })

  it('Escape goes to the text after the table and not to the page', () => {
    const { editor } = editing(`${TABLE}\n\nafter`, '1')
    const heard = vi.fn()
    page.addEventListener('keydown', heard)
    press(editor, 'Escape')
    page.removeEventListener('keydown', heard)
    expect(heard).not.toHaveBeenCalled()
    type(editor, '>')
    expect(editor.getText()).toContain('>after')
  })

  it.each([
    ['ends the text', TABLE],
    ['is above another', `${TABLE}\n\n${TABLE}`],
  ])('Escape makes a place to write when the table %s, which saves nothing until something is written', (_, md) => {
    const { editor, saved } = editing(md, '1')
    press(editor, 'Escape')
    expect(blocks(editor).slice(0, 2)).toEqual([TABLE_NODE, 'paragraph'])
    expect(saved()).toBe(md)
    type(editor, 'x')
    expect(saved()).toBe(md.replace(TABLE, `${TABLE}\n\nx`))
  })

  it.each([{ shiftKey: true }, { ctrlKey: true }, { metaKey: true }])('Enter with %o breaks no line', (held) => {
    const { editor, saved } = editing(TABLE, '1')
    press(editor, 'Enter', held)
    expect(saved()).toBe(TABLE)
  })

  it.each([
    ['Alt+0', { code: 'Digit0', key: '0', ctrlKey: true, altKey: true }],
    ['Alt+1', { code: 'Digit1', key: '1', ctrlKey: true, altKey: true }],
    ['Alt+C', { code: 'KeyC', key: 'c', ctrlKey: true, altKey: true }],
    ['Shift+7', { code: 'Digit7', key: '7', ctrlKey: true, shiftKey: true }],
    ['Shift+8', { code: 'Digit8', key: '8', ctrlKey: true, shiftKey: true }],
    ['Shift+9', { code: 'Digit9', key: '9', ctrlKey: true, shiftKey: true }],
    ['Shift+B', { code: 'KeyB', key: 'b', ctrlKey: true, shiftKey: true }],
  ])('Ctrl+%s makes no block of a cell', (_, held) => {
    const { editor, saved } = editing(TABLE, '1')
    press(editor, held.key, held)
    expect(saved()).toBe(TABLE)
  })
})

describe('the actions of a table', () => {
  it.each([
    ['row below', rowBelow, '1', '| a | b |\n| :-- | --: |\n| 1 | 2 |\n|  |  |\n| 3 | 4 |', [2, 0, '']],
    ['row below the header', rowBelow, 'b', '| a | b |\n| :-- | --: |\n|  |  |\n| 1 | 2 |\n| 3 | 4 |', [1, 1, '']],
    ['column right', columnRight, '1', '| a |  | b |\n| :-- | --- | --: |\n| 1 |  | 2 |\n| 3 |  | 4 |', [1, 1, '']],
    ['delete row', deleteRow, '2', '| a | b |\n| :-- | --: |\n| 3 | 4 |', [1, 1, '4']],
    ['delete the last row', deleteRow, '3', '| a | b |\n| :-- | --: |\n| 1 | 2 |', [1, 0, '1']],
    ['delete column', deleteColumn, '1', '| b |\n| --: |\n| 2 |\n| 4 |', [1, 0, '2']],
    ['delete the last column', deleteColumn, '4', '| a |\n| :-- |\n| 1 |\n| 3 |', [2, 0, '3']],
  ])('%s changes the table and keeps the caret near', (_, action, from, text, to) => {
    const { editor, saved } = editing(TABLE, from)
    expect(action(editor.state, editor.view.dispatch)).toBe(true)
    editor.state.doc.check()
    expect(saved()).toBe(text)
    expect(caret(editor)).toEqual(to)
  })

  it('a new or a deleted row leaves the stored spelling of the others', () => {
    const md = 'a|b\n-|-\n1|2\n3|4'
    const added = editing(md, '1')
    rowBelow(added.editor.state, added.editor.view.dispatch)
    expect(added.saved()).toBe('a|b\n-|-\n1|2\n|  |  |\n3|4')
    const deleted = editing(md, '1')
    deleteRow(deleted.editor.state, deleted.editor.view.dispatch)
    expect(deleted.saved()).toBe('a|b\n-|-\n3|4')
  })

  it.each([
    ['delete the header', deleteRow, TABLE, 'a'],
    ['delete the last column', deleteColumn, '| a |\n| - |\n| 1 |', 'a'],
    ['go over the most columns', columnRight, `|${' h |'.repeat(MAX_COLUMNS)}\n|${' - |'.repeat(MAX_COLUMNS)}`, 'h'],
    ['go over the most cells', rowBelow, `| h |\n| - |${'\n| x |'.repeat(MAX_CELLS - 1)}`, 'h'],
    ['go over the most cells of a text', rowBelow, `| h |\n| - |\n\n| o |\n| - |${'\n| x |'.repeat(MAX_CELLS - 2)}`, 'h'],
    ['change text outside a table', rowBelow, 'text', 'text'],
  ])('cannot %s', (_, action, md, from) => {
    const { editor, saved } = editing(md, from)
    const dispatch = vi.fn()
    expect(action(editor.state)).toBe(false)
    expect(action(editor.state, dispatch)).toBe(false)
    expect(dispatch).not.toHaveBeenCalled()
    expect(saved()).toBe(md)
  })

  it('undo takes back one action at a time', () => {
    const { editor, saved } = editing(TABLE, '4')
    type(editor, '!')
    press(editor, 'Tab')
    type(editor, '5')
    columnRight(editor.state, editor.view.dispatch)
    editor.commands.undo()
    expect(saved()).toBe(`${TABLE.replace('4', '4!')}\n| 5 |  |`)
    // What is typed at once in a new row goes with it.
    editor.commands.undo()
    expect(saved()).toBe(TABLE.replace('4', '4!'))
  })
})

describe('taking a table out', () => {
  it('Backspace in an empty one removes it', () => {
    const { editor } = editing(`${EMPTY}\n\nafter`)
    press(editor, 'Backspace')
    expect(blocks(editor)).toEqual(['paragraph', 'paragraph'])
    type(editor, 'x')
    expect(editor.getText()).toBe('x\n\nafter')
  })

  it('Backspace at the start of a cell keeps one that says something', () => {
    const { editor, saved } = editing(TABLE, '3')
    editor.commands.setTextSelection(place(editor, '3'))
    expect(press(editor, 'Backspace').defaultPrevented).toBe(true)
    expect(saved()).toBe(TABLE)
    expect(caret(editor)).toEqual([2, 0, ''])
  })

  it.each([
    ['at the end of a cell', '3'],
    ['in an empty cell', undefined],
  ])('Delete %s joins nothing to it', (_, word) => {
    const md = TABLE.replace('| a |', '|  |')
    const { editor, saved } = editing(md, word)
    expect(press(editor, 'Delete').defaultPrevented).toBe(true)
    expect(saved()).toBe(md)
  })

  it('Backspace after one selects it, and again removes it', () => {
    const { editor, saved } = editing(`${TABLE}\n\nafter`, 'after')
    editor.commands.setTextSelection(place(editor, 'after'))
    press(editor, 'Backspace')
    expect(editor.state.selection).toBeInstanceOf(NodeSelection)
    press(editor, 'Backspace')
    expect(saved()).toBe('after')
  })

  it.each([
    ['from the text above into it', 'ab', 1, '3', 'a\n\nbelow'],
    ['from the text below into it', 'below', 2, '1', 'above\n\nlow'],
    ['from above to below', 'ab', 1, 'below', 'abelow'],
  ])('deleting a selection made %s takes the whole table', (_, from, offset, to, left) => {
    const { editor, saved } = editing(`above\n\n${TABLE}\n\nbelow`)
    draw(editor, place(editor, from) + offset, place(editor, to))
    press(editor, 'Backspace')
    expect(saved()).toBe(left)
    editor.commands.undo()
    press(editor, 'Backspace')
    expect(saved()).toBe(left)
  })
})

it('typing over a table and the text below it takes their place, under another table', () => {
  const { editor, saved } = editing(`${EMPTY}\n\n${TABLE}\n\nbelow`)
  draw(editor, place(editor, 'below') + 2, place(editor, '1'))
  type(editor, 'x')
  expect(saved()).toBe(`${EMPTY}\n\nxlow`)
})

describe('a selection that starts in a cell', () => {
  it.each([
    ['a later cell', '4', '23'],
    ['an earlier cell', 'a', '1'],
    ['the text after the table', 'after', '23'],
  ])('ends at its edge when it is drawn to %s', (_, to, words) => {
    const { editor } = editing(`${TABLE.replace('| 2 |', '| 123 |')}\n\nafter`)
    draw(editor, place(editor, '123') + 1, place(editor, to))
    const { from, to: end } = editor.state.selection
    expect(editor.state.doc.textBetween(from, end)).toBe(words)
  })

  it('is copied as text, not as a table of one cell', () => {
    const { editor } = editing(TABLE)
    editor.commands.setTextSelection({ from: place(editor, '3'), to: place(editor, '3') + 1 })
    const { dom, text } = editor.view.serializeForClipboard(editor.state.selection.content())
    expect(dom.querySelector('table')).toBeNull()
    expect(text).toBe('3')
  })
})

describe('typing in a cell', () => {
  it.each(['---', '***', '# x', '- x', '* x', '1. x', '> x', '```x', '``` x', '[ ] x'])('leaves %j the text it is', (text) => {
    const { editor, saved } = editing(TABLE.replace('| 1 |', '|  |'), 'b')
    press(editor, 'Tab')
    type(editor, text)
    expect(saved()).toBe(TABLE.replace('| 1 |', `| ${text} |`))
  })

  it('makes marks and issue mentions of what says so', () => {
    const { editor, saved } = editing(TABLE.replace('| 1 |', '|  |'), 'b')
    press(editor, 'Tab')
    type(editor, '**so** ZIR-12 [x](https://example.com/a)')
    expect(saved()).toBe(TABLE.replace('| 1 |', '| **so** ZIR-12 [x](https://example.com/a) |'))
    expect(JSON.stringify(editor.getJSON())).toContain('issueMention')
  })
})

describe('the menus of a cell', () => {
  it.each([
    ['@', 'mention'],
    ['/', undefined],
  ])('typing %s opens %s: the block menu has nothing for a cell', (sign, menu) => {
    const { editor } = editing(TABLE.replace('| 1 |', '|  |'), 'b')
    press(editor, 'Tab')
    vi.spyOn(editor.view, 'coordsAtPos').mockReturnValue({ left: 0, right: 0, top: 0, bottom: 0 })
    type(editor, sign)
    trackTriggers(editor)
    expect(menuSig() ?? undefined).toBe(menu)
    closeTriggerMenu()
  })
})

describe('dropping on a table', () => {
  const dropped = (editor: Editor, at: number, data: Record<string, string>) => {
    vi.spyOn(editor.view, 'posAtCoords').mockReturnValue({ pos: at, inside: -1, affinity: 0 })
    const dataTransfer = { getData: (kind: string) => data[kind] ?? '', files: [] }
    editor.view.dom.dispatchEvent(Object.assign(new Event('drop', { bubbles: true, cancelable: true }), { dataTransfer, clientX: 0, clientY: 0 }))
    editor.state.doc.check()
  }

  it('puts text into the cell, on its line', () => {
    const { editor, saved } = editing(TABLE)
    dropped(editor, place(editor, '1') + 1, { 'text/plain': 'one\n\ntwo' })
    expect(saved()).toBe(TABLE.replace('| 1 |', '| 1one two |'))
  })

  it('leaves a rule dragged onto a cell where it was', () => {
    const { editor, saved } = editing(`---\n\n${TABLE}`)
    editor.commands.setNodeSelection(0)
    editor.view.dragging = { slice: editor.state.selection.content(), move: true }
    dropped(editor, place(editor, '1') + 1, {})
    expect(saved()).toBe(`---\n\n${TABLE}`)
  })

  it('finds the nearest cell for a place between two', () => {
    const { editor } = editing(TABLE)
    const { doc } = editor.state
    expect(doc.resolve(textPlace(doc, place(editor, '1') + 2)).parent.textContent).toBe('2')
    const text = editing('text').editor.state.doc
    expect(textPlace(text, 0)).toBe(0)
  })
})

describe('pasting', () => {
  it.each([
    ['line breaks and pipes', { 'text/plain': 'one\r\ntwo | three\n\n  four\n' }, 'one two \\| three four'],
    ['Markdown', { 'text/plain': 'so **bold**\n@{m_1}' }, 'so **bold** @{m_1}'],
    ['a table', { 'text/plain': '| x | y |\n| - | - |' }, '\\| x \\| y \\| \\| - \\| - \\|'],
    ['paragraphs of a web page', { 'text/html': '<p>one<br>two</p><ul><li><b>three</b></li><li>four</li></ul>', 'text/plain': 'x' }, 'one two **three** four'],
    ['a table of a web page', { 'text/html': '<table><tr><td>x</td><td>y</td></tr></table>', 'text/plain': 'x' }, 'x y'],
  ])('%s into a cell stays on its line', (_, data, cell) => {
    const { editor, saved } = editing(TABLE, '1')
    paste(editor, data)
    expect(saved()).toBe(TABLE.replace('| 1 |', `| 1${cell} |`))
  })

  it('an address over selected words of a cell makes them a link', () => {
    const { editor, saved } = editing(TABLE)
    editor.commands.setTextSelection({ from: place(editor, '1'), to: place(editor, '1') + 1 })
    paste(editor, { 'text/plain': 'https://example.com/a' })
    expect(saved()).toBe(TABLE.replace('| 1 |', '| [1](https://example.com/a) |'))
  })

  it.each([
    ['a picture nobody can upload', {}],
    ['blank text', { 'text/plain': ' \n' }],
    ['a rule', { 'text/html': '<hr>', 'text/plain': '' }],
  ])('%s over selected words of a cell leaves the words', (_, data) => {
    const { editor, saved } = editing(TABLE)
    editor.commands.setTextSelection({ from: place(editor, '1'), to: place(editor, '1') + 1 })
    paste(editor, data as Record<string, string>)
    expect(saved()).toBe(TABLE)
  })

  it.each([
    ['its alignment', '<table><tr><th>a</th><th style="text-align:right">b</th></tr><tr><td>1</td><td>2</td></tr></table>', '| a | b |\n| --- | --: |\n| 1 | 2 |'],
    ['cells of several lines', '<table><thead><tr><th>a</th></tr></thead><tbody><tr><td><p>1</p><p>2</p></td></tr></tbody></table>', '| a |\n| --- |\n| 1 2 |'],
    ['cells that span and rows of several lengths', '<table><tr><td colspan="2">a</td><td rowspan="2">b</td></tr><tr><td>1</td></tr></table>', '| a |  | b |\n| --- | --- | --- |\n| 1 |  |  |'],
  ])('a table of a web page is a table, with %s', (_, html, md) => {
    const { editor, saved } = editing('')
    paste(editor, { 'text/html': html, 'text/plain': 'x' })
    expect(saved()).toBe(md)
  })

  it('a copied table goes in as a table and out as Markdown', () => {
    const { editor } = editing(`${TABLE}\n\nafter`)
    editor.commands.setNodeSelection(0)
    const { dom, text } = editor.view.serializeForClipboard(editor.state.selection.content())
    expect(text).toBe(TABLE)
    const other = editing('')
    paste(other.editor, { 'text/html': dom.innerHTML, 'text/plain': text })
    expect(other.saved()).toBe(TABLE)
  })
})
