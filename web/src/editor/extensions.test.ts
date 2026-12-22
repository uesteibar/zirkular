import { Editor, getExtensionField, getSchema, sortExtensions, type JSONContent } from '@tiptap/core'
import { MarkdownManager } from '@tiptap/markdown'
import { EditorState, TextSelection, type Command } from '@tiptap/pm/state'
import { liftListItem, sinkListItem, splitListItem } from '@tiptap/pm/schema-list'
import { Marked, type marked } from 'marked'
import { describe, expect, it } from 'vitest'
import { descriptionExtensions } from './extensions'
import { inlineOnly } from './paste'

// Each manager gets its own marked: tokenizers registered on the shared one would leak between tests.
const manager = () => new MarkdownManager({ extensions: descriptionExtensions(), marked: new Marked() as unknown as typeof marked })
const roundTrip = (md: string) => {
  const m = manager()
  return m.serialize(m.parse(md)).trim()
}

describe('the description editor reads and writes the stored Markdown', () => {
  it.each([
    ['a heading', '## Scope'],
    ['a bulleted list', '- one\n- two'],
    ['a numbered list', '1. first\n2. second'],
    ['inline code, bold, italic and a link', 'Use `seq` with **care** and *taste*, see [the docs](https://example.com/a).'],
    ['a code block', '```\nlet a = 1\n```'],
    ['a quote', '> not now'],
    ['a mention', 'Ask @{m_f1f9462240a6} first.'],
    ['a checklist', '- [ ] one\n- [x] two'],
    ['a code block with its language', '```ts\nlet a = 1\n```'],
    ['a divider', 'Above\n\n---\n\nBelow'],
    ['an issue mention', 'Blocked by ZIR-12 until Friday.'],
  ])('keeps %s as it was written', (_, md) => {
    expect(roundTrip(md)).toBe(md)
  })

  it('keeps blocks apart by a blank line', () => {
    expect(roundTrip('First.\n\nSecond.')).toBe('First.\n\nSecond.')
  })

  it('keeps a single line break inside a paragraph', () => {
    expect(roundTrip('One line\nnext line')).toBe('One line\nnext line')
  })

  it('turns a mention into a node and not text', () => {
    const doc = JSON.stringify(manager().parse('Ask @{m_1}.'))
    expect(doc).toContain('"type":"mention"')
    expect(doc).toContain('"id":"m_1"')
  })

  it('turns an issue key into an issue node', () => {
    const doc = JSON.stringify(manager().parse('See ZIR-12.'))
    expect(doc).toContain('"type":"issueMention"')
    expect(doc).toContain('"key":"ZIR-12"')
  })

  it('leaves a key that is no issue as text', () => {
    const m = new MarkdownManager({ extensions: descriptionExtensions({ knownIssue: (key) => key === 'ZIR-1' }), marked: new Marked() as unknown as typeof marked })
    const doc = JSON.stringify(m.parse('UTF-8 and ZIR-1'))
    expect(doc.match(/"type":"issueMention"/g)).toHaveLength(1)
  })
})

describe('files of the issue in the editor', () => {
  const shot = '![the shot](/api/files/a_ef1a8a4c6ae9/shot.png)'

  it('keeps a picture of an issue file as it was written, and as a node, not text', () => {
    expect(roundTrip(`Look:\n\n${shot}`)).toBe(`Look:\n\n${shot}`)
    expect(JSON.stringify(manager().parse(shot))).toContain('"type":"issueFile"')
  })

  it('keeps a picture in the middle of a sentence where it is', () => {
    expect(roundTrip(`before ${shot} after`)).toBe(`before ${shot} after`)
  })

  it('keeps a picture from anywhere else as the text it was, so saving the description loses nothing', () => {
    const md = '![cat](https://x.test/cat.png)'
    expect(roundTrip(md)).toContain('https://x.test/cat.png')
    expect(JSON.stringify(manager().parse(md))).not.toContain('"type":"issueFile"')
  })

  it('writes nothing for a file still going up, so a save in the meantime holds no half-made text', () => {
    const doc = { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'a ' }, { type: 'fileUpload', attrs: { token: 'u1' } }, { type: 'text', text: ' b' }] }] }
    expect(manager().serialize(doc).trim()).toBe('a  b')
  })
})

const schema = getSchema(descriptionExtensions())
const checked = (doc: JSONContent) => {
  const node = schema.nodeFromJSON(doc)
  node.check()
  return node
}
/** Puts the caret at the start of `word`, runs one editor command and returns the Markdown that would be saved. */
const edit = (md: string, word: string, command: Command) => {
  const m = manager()
  const doc = checked(m.parse(md))
  let at = -1
  doc.descendants((node, pos) => {
    if (at < 0 && node.isText && node.text!.includes(word)) at = pos + node.text!.indexOf(word)
  })
  let state = EditorState.create({ doc, selection: TextSelection.create(doc, at) })
  expect(command(state, (tr) => (state = state.apply(tr)))).toBe(true)
  state.doc.check()
  return m.serialize(state.doc.toJSON()).trim()
}

const NESTED = '- [ ] parent\n  - [ ] child one\n  - [x] child two\n- [ ] next'

describe('what Markdown nests under a task item', () => {
  it.each([
    ['task items', NESTED],
    ['task items four deep', '- [ ] a\n  - [ ] b\n    - [ ] c\n      - [x] d\n- [ ] e'],
    ['a plain bullet', '- [ ] with a bullet\n  - a plain child\n- [ ] last'],
    ['a numbered list', '- [ ] a\n  1. one\n  2. two\n- [ ] b'],
    ['bullets and tasks mixed', '- [ ] a\n  - b\n    - [ ] c\n  - d\n- [ ] e'],
    ['a code block', '- [ ] a\n  ```js\n  let x = 1\n  ```\n- [ ] b'],
    ['a second paragraph', '- [ ] a\n\n  second\n\n- [ ] b'],
    ['a quote', '- [ ] a\n  > said\n- [ ] b'],
    ['a heading and a divider', '- [ ] a\n  ## head\n  ---\n- [ ] b'],
    ['text after a nested list', '- [ ] a\n  - [ ] b\n\n  more of a\n- [ ] c'],
    ['an empty bullet that has its own child', '- [ ] a\n  - &nbsp;\n    - b'],
  ])('is a valid document with %s, written back as it was', (_, md) => {
    checked(manager().parse(md))
    expect(roundTrip(md)).toBe(md)
  })

  it('is a valid document with text after a task list inside a bullet', () => {
    const md = '- [ ] w\n  - a\n    - [ ] p\n\n    more of a\n- [ ] last'
    checked(manager().parse(md))
    expect(roundTrip(roundTrip(md))).toBe(roundTrip(md))
    expect(roundTrip(md)).toContain('more of a')
  })

  it.each([
    ['text indented a little past a sub-list, in a task under a bullet', '- [ ] w\n  - a\n    - [ ] p\n\n     more of a'],
    ['an empty numbered item', '- [ ] a\n  1. \n  2. c'],
    ['an emptied quote', '- [ ] a\n  >\n- [ ] b'],
  ])('is a valid document with %s', (_, md) => {
    checked(manager().parse(md))
    expect(roundTrip(roundTrip(md))).toBe(roundTrip(md))
  })

  const taskItem = () => schema.nodes.taskItem!

  it.each<[string, string, () => Command, string]>([
    ['lifting a child out', 'child one', () => liftListItem(taskItem()), '- [ ] parent\n- [ ] child one\n  - [x] child two\n- [ ] next'],
    ['splitting the parent at its start', 'parent', () => splitListItem(taskItem()), '- [ ] \n- [ ] parent\n  - [ ] child one\n  - [x] child two\n- [ ] next'],
    ['indenting a sibling under it', 'next', () => sinkListItem(taskItem()), '- [ ] parent\n  - [ ] child one\n  - [x] child two\n  - [ ] next'],
  ])('survives %s', (_, word, command, saved) => {
    expect(edit(NESTED, word, command())).toBe(saved)
  })
})

/** Press a key in a headless editor: the handlers run in the order the editor's keymaps do, until one takes it. */
const press = (md: string, word: string, key: string) => {
  const editor = new Editor({ element: null, extensions: descriptionExtensions(), content: md, contentType: 'markdown' })
  let at = 0
  editor.state.doc.descendants((node, pos) => {
    if (node.isText && node.text!.includes(word)) at = pos + node.text!.indexOf(word)
  })
  editor.commands.setTextSelection(at)
  for (const extension of sortExtensions([...editor.extensionManager.extensions].reverse())) {
    const { name, options, storage } = extension
    const context = { name, options, storage, editor, type: editor.schema.nodes[name] }
    const keys = getExtensionField<(() => Record<string, (props: { editor: Editor }) => boolean>) | undefined>(extension, 'addKeyboardShortcuts', context)?.call(context)
    if (keys?.[key]?.({ editor })) break
  }
  return editor.getMarkdown()
}

describe('Tab and Shift-Tab act on the item the caret is in', () => {
  const UNDER = '- [ ] parent\n  - one\n  - two\n- [ ] next'

  it('keeps the parent task when a bullet under it is outdented', () => {
    expect(press(UNDER, 'one', 'Shift-Tab')).toContain('- [ ] parent')
  })

  it('does not indent the parent task from a bullet that cannot indent', () => {
    expect(press('- [ ] first\n- [ ] parent\n  - one', 'one', 'Tab')).toBe('- [ ] first\n- [ ] parent\n  - one')
  })

  it('indents a bullet under its sibling', () => {
    expect(press(UNDER, 'two', 'Tab')).toBe('- [ ] parent\n  - one\n    - two\n- [ ] next')
  })

  it.each([
    ['Tab', '- [ ] parent\n- [ ] next', '- [ ] parent\n  - [ ] next'],
    ['Shift-Tab', '- [ ] parent\n  - [ ] next', '- [ ] parent\n- [ ] next'],
  ])('%s moves a task item', (key, from, to) => {
    expect(press(from, 'next', key)).toBe(to)
  })
})

const parse = (md: string) => new MarkdownManager({ extensions: descriptionExtensions() }).parse(md)

describe('inlineOnly', () => {
  it('lets one line of pasted text go into the paragraph the caret is in, marks and all', () => {
    const nodes = inlineOnly(parse('see [the docs](https://example.com/a) now'))
    expect(nodes?.map((n) => n.text)).toEqual(['see ', 'the docs', ' now'])
    expect(nodes?.[1]?.marks?.[0]).toMatchObject({ type: 'link', attrs: { href: 'https://example.com/a' } })
  })

  it('makes a pasted web address a link', () => {
    const nodes = inlineOnly(parse('https://example.org/p'))
    expect(nodes?.[0]?.marks?.[0]).toMatchObject({ type: 'link', attrs: { href: 'https://example.org/p' } })
  })

  it.each([
    ['two paragraphs', 'one\n\ntwo'],
    ['a list', '- one\n- two'],
    ['a heading', '## Scope'],
    ['a code block', '```\nlet a\n```'],
  ])('leaves %s to be pasted as blocks', (_name, md) => {
    expect(inlineOnly(parse(md))).toBeNull()
  })
})
