// @vitest-environment jsdom
import { Editor } from '@tiptap/core'
import { TextSelection } from '@tiptap/pm/state'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { dueMarks, dueTextOf, followDueText, placeOf, showDueMarks, type DueMark, type DueMarkKind } from './dueMark'
import { descriptionExtensions } from './extensions'
import { keepSource } from './keepSource'
import { readMarkdown } from './readMarkdown'

const open: Editor[] = []
afterEach(() => {
  open.splice(0).forEach((editor) => editor.destroy())
  document.body.innerHTML = ''
  vi.useRealTimers()
})

const WORDS = 'by friday'
const onWords = vi.fn<(mark: DueMark) => void>()

const editing = (md: string) => {
  onWords.mockClear()
  const editor = new Editor({
    element: document.body.appendChild(document.createElement('div')),
    extensions: [...descriptionExtensions(), dueMarks(onWords)],
    content: readMarkdown(md),
    editorProps: { handleScrollToSelection: () => true },
  })
  open.push(editor)
  return editor
}
const wordsIn = (editor: Editor, words = WORDS) => {
  const text = dueTextOf(editor.state.doc)
  const from = text.text.indexOf(words)
  return placeOf(text, { from, to: from + words.length })
}
const show = (editor: Editor, mark: Omit<DueMark, 'of'> | null) => showDueMarks(editor, mark ? [{ ...mark, of: 'due' }] : [])
/** An editor with its "by friday" marked and the caret `off` places after it. */
const marked = (md: string, kind: DueMarkKind, off = 0) => {
  const editor = editing(md)
  const place = wordsIn(editor)
  show(editor, { ...place, kind })
  editor.view.dispatch(editor.state.tr.setSelection(TextSelection.create(editor.state.doc, place.to + off)))
  return editor
}
const press = (editor: Editor, key: string, more: KeyboardEventInit = {}) => {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...more })
  editor.view.dom.dispatchEvent(event)
  return event.defaultPrevented
}
const drawn = (editor: Editor) => [...editor.view.dom.querySelectorAll('.due-words')].map((e) => [e.textContent, e.classList.contains('offer')])
const LIST = '- first\n- send it by friday'
const TABLE = '| a | b |\n| --- | --- |\n| by friday | 2 |'

describe('the text of a description that can hold a date', () => {
  it('leaves out code, links and quotes, and keeps every block on its own line', () => {
    const { text } = dueTextOf(editing('Send\n\n`by friday` and [by monday](https://example.com)\n\n> by tuesday\n\n```\nby sunday\n```\n\n- by Jan 5').state.doc)
    expect(text).not.toMatch(/friday|monday|tuesday|sunday/)
    expect(text.split('\n').at(0)).toBe('Send')
    expect(text.split('\n').at(-1)).toBe('by Jan 5')
  })

  it.each([
    ['a paragraph after others', 'One\n\nTwo 🎉 by friday'],
    ['words of two styles', 'Send it by **friday**'],
    ['a line after a break', 'One\\\nby friday'],
    ['text after a person', 'Ask @{u_1} by friday'],
    ['a list', LIST],
    ['a table', TABLE],
  ])('says where the words stand in %s', (_, md) => {
    const editor = editing(md)
    const { from, to } = wordsIn(editor)
    expect(editor.state.doc.textBetween(from, to)).toBe(WORDS)
  })
})

describe('the words of a date in the description', () => {
  it('are drawn, and the saved text does not change by a byte', () => {
    const md = 'Send   it *by friday*, please  \n* and more'
    const editor = marked(md, 'offer')
    expect(drawn(editor)).toEqual([[WORDS, true]])
    expect(keepSource(md, editor.getJSON())).toBe(md)
    show(editor, null)
    expect(drawn(editor)).toEqual([])
  })

  it('stay marked where they are while other text is typed', () => {
    const editor = marked('Send it by friday', 'set')
    editor.view.dispatch(editor.state.tr.insertText('Please s', 1, 2))
    expect(drawn(editor)).toEqual([[WORDS, false]])
  })

  it.each([
    ['a paragraph', 'Send it by friday'],
    ['a list', LIST],
    ['a table', TABLE],
  ])('are accepted with Tab right after them in %s', (_, md) => {
    const editor = marked(md, 'offer')
    const before = editor.getJSON()
    expect(press(editor, 'Tab')).toBe(true)
    expect(onWords).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ of: 'due', kind: 'offer' }))
    expect(editor.getJSON()).toEqual(before)
  })

  it('leave Tab as it is anywhere else, for Shift+Tab and once they are set', () => {
    const list = marked(LIST, 'offer', -1)
    press(list, 'Tab')
    expect(keepSource('', list.getJSON())).toBe('- first\n  - send it by friday')
    const table = marked(TABLE, 'offer', -1)
    press(table, 'Tab')
    expect(table.state.selection.$from.parent.textContent).toBe('2')
    expect(press(marked('Send it by friday', 'offer', -1), 'Tab')).toBe(false)
    expect(press(marked('Send it by friday', 'offer'), 'Tab', { shiftKey: true })).toBe(false)
    expect(press(marked('Send it by friday', 'set'), 'Tab')).toBe(false)
    expect(onWords).not.toHaveBeenCalled()
  })

  it('are undone with Backspace right after them, which takes no letter', () => {
    const editor = marked('Send it by friday', 'set')
    expect(press(editor, 'Backspace')).toBe(true)
    expect(onWords).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ of: 'due', kind: 'set' }))
    expect(editor.getText()).toBe('Send it by friday')
    show(editor, null)
    press(editor, 'Backspace')
    press(marked('Send it by friday', 'offer'), 'Backspace')
    press(marked('Send it by friday now', 'set', 1), 'Backspace')
    expect(onWords).not.toHaveBeenCalled()
  })
})

describe('the words of a date and of a repeat together', () => {
  const both = () => {
    const editor = editing('Send it by friday\n\nand every monday')
    showDueMarks(editor, [
      { ...wordsIn(editor), kind: 'offer', of: 'due' },
      { ...wordsIn(editor, 'every monday'), kind: 'offer', of: 'repeat' },
    ])
    return editor
  }

  it('are both drawn, each saying what a click does', () => {
    const titles = [...both().view.dom.querySelectorAll<HTMLElement>('.due-words')].map((e) => [e.textContent, e.title])
    expect(titles).toEqual([
      [WORDS, 'Click: set as due date'],
      ['every monday', 'Click: set as repeat'],
    ])
  })

  it('answer for themselves to the key right after them', () => {
    const editor = both()
    editor.view.dispatch(editor.state.tr.setSelection(TextSelection.create(editor.state.doc, wordsIn(editor, 'every monday').to)))
    expect(press(editor, 'Tab')).toBe(true)
    expect(onWords).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ of: 'repeat', kind: 'offer' }))
  })
})

describe('reading the description as it changes', () => {
  it('waits for an IME to be done with its word', () => {
    vi.useFakeTimers()
    const editor = editing('Send it')
    const read: string[] = []
    const stop = followDueText(editor, (text) => read.push(text.text))
    const type = (text: string) => editor.view.dispatch(editor.state.tr.insertText(text, editor.state.doc.content.size - 1))
    type(' by')
    editor.view.dom.dispatchEvent(new CompositionEvent('compositionstart', { bubbles: true }))
    type(' friday')
    expect(read).toEqual(['Send it by'])
    editor.view.dom.dispatchEvent(new CompositionEvent('compositionend', { bubbles: true }))
    vi.runAllTimers()
    expect(read).toEqual(['Send it by', 'Send it by friday'])
    stop()
    type('!')
    expect(read).toHaveLength(2)
  })
})
