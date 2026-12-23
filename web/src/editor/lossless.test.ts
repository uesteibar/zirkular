import { getSchema, type JSONContent } from '@tiptap/core'
import { liftListItem, sinkListItem, splitListItem } from '@tiptap/pm/schema-list'
import { EditorState, TextSelection, type Command, type Transaction } from '@tiptap/pm/state'
import { describe, expect, it } from 'vitest'
import { parseMarkdown } from '../ui/markdown'
import { descriptionExtensions } from './extensions'
import { keepSource } from './keepSource'
import { readMarkdown } from './readMarkdown'
import { writeMarkdown } from './writeMarkdown'

const schema = getSchema(descriptionExtensions())
const checked = (doc: JSONContent) => {
  const node = schema.nodeFromJSON(doc)
  node.check()
  return node
}
/** Every block written again, as if all of it had been edited. */
const rewrite = (md: string) => writeMarkdown(readMarkdown(md))

const at = (state: EditorState, word: string) => {
  let found = -1
  state.doc.descendants((node, pos) => {
    if (found < 0 && node.isText && node.text!.includes(word)) found = pos + node.text!.indexOf(word)
  })
  if (found < 0) throw new Error(`no "${word}" in the document`)
  return found
}
/** Loads `md`, changes the document and returns what the editor would save. */
const edited = (md: string, change: (state: EditorState) => Transaction) => {
  let state = EditorState.create({ doc: checked(readMarkdown(md)) })
  state = state.apply(change(state))
  state.doc.check()
  return keepSource(md, state.doc.toJSON())
}
const typeAfter = (word: string, text: string) => (state: EditorState) => state.tr.insertText(text, at(state, word) + word.length)
const appendParagraph = (text: string) => (state: EditorState) =>
  state.tr.insert(state.doc.content.size, state.schema.nodes.paragraph!.create(null, state.schema.text(text)))

/** Text the reader draws as it is typed, and constructs it draws from a spelling the editor would not choose. */
const AS_TYPED: [string, string][] = [
  ['a table', '| a | b |\n| - | - |\n| 1 | 2 |'],
  ['struck text', 'a ~~gone~~ b'],
  ['a fifth-level heading', '##### five'],
  ['a heading mark inside an item', '- # heading'],
  ['a box after a number', '1. [ ] x'],
  ['a box in a paragraph', '[ ] text'],
  ['double brackets', '[[x]]'],
  ['an HTML block', '<div>\n  <b>x</b>\n</div>'],
  ['a line break tag', 'a<br>b'],
  ['an HTML comment', '<!-- note -->'],
  ['a generic type', 'Vec<String>'],
  ['an arrow', 'a -> b'],
  ['an ampersand', 'R&D'],
  ['an underscore in a word', 'snake_case'],
  ['a tilde', '~20'],
  ['an asterisk between numbers', '2 * 3'],
  ['a picture from elsewhere', '![x](https://example.com/x.png)'],
  ['a reference link and its definition', 'see [the docs][d]\n\n[d]: https://example.com/docs'],
  ['a footnote', 'so[^1]\n\n[^1]: because'],
  ['a backslash', 'a\\_b and c\\*d'],
  ['entities', '&amp; &lt;x&gt; &nbsp; &copy;'],
  ['a setext heading', 'Title\n==='],
  ['a plus list', '+ a\n+ b'],
  ['a tilde fence', '~~~\ncode\n~~~'],
  ['indented code', 'a\n\n    let x = 1\n    let y = 2'],
  ['closing heading marks', '## Scope ##'],
  ['an angle-bracket address', '<https://example.com>'],
  ['underscored emphasis', '_a_ and __b__'],
  ['a trailing double space', 'a  \nb'],
  ['a bare address', 'see https://example.com/a_b?x=1&y=2 now'],
  ['an address at the end of a sentence', 'Go to https://example.com/a.'],
  ['bold around an issue key', '**ZIR-151** done'],
  ['italics around a mention', '*ask @{m_1} first*'],
  ['bold around a file', '**![shot](/api/files/a_1/shot.png)**'],
  ['bold around code', '**`code`**'],
  ['a link around code', '[`x`](https://example.com/x)'],
  ['bold around a link and words', '**see [the docs](https://example.com/a) now**'],
  ['a quote mark alone', '>'],
  ['a letter step under a number', '1. one\n11b. text'],
]

describe('text the reader draws as typed is written back as typed, in a block that was edited too', () => {
  it.each(AS_TYPED.filter(([name]) => !['a plus list', 'underscored emphasis', 'a setext heading', 'indented code', 'a letter step under a number'].includes(name)))(
    'keeps %s',
    (_, md) => {
      checked(readMarkdown(md))
      expect(rewrite(md)).toBe(md)
    },
  )

  it.each(AS_TYPED)('keeps %s when another block is edited', (_, md) => {
    expect(edited(`${md}\n\nlast`, typeAfter('last', ' word'))).toBe(`${md}\n\nlast word`)
  })

  it.each(AS_TYPED)('draws %s the same after every block is written again', (_, md) => {
    expect(parseMarkdown(rewrite(md))).toEqual(parseMarkdown(md))
  })

  it('reads a line that is not indented under a step as a paragraph of its own', () => {
    expect(readMarkdown('1. one\n11b. text').content!.map((b) => b.type)).toEqual(['orderedList', 'paragraph'])
  })

  it('keeps the marks around an issue key, a mention and a file', () => {
    const marks = (md: string) => readMarkdown(md).content![0]!.content![0]!.marks?.map((m) => m.type)
    expect(marks('**ZIR-151**')).toEqual(['bold'])
    expect(marks('*@{m_1}*')).toEqual(['italic'])
    expect(marks('**![s](/api/files/a_1/s.png)**')).toEqual(['bold'])
  })

  it('reads a picture from elsewhere as text, not as a file', () => {
    expect(readMarkdown('![x](https://example.com/x.png)').content![0]!.content).toEqual([{ type: 'text', text: '![x](https://example.com/x.png)' }])
  })

  it('writes a link whose text is its address bare', () => {
    expect(rewrite('see [https://example.com/a](https://example.com/a) now')).toBe('see https://example.com/a now')
  })

  it.each([
    ['runs into the next word', 'https://example.com/a', 'b'],
    ['ends in punctuation the reader would cut off', 'https://example.com/a.', ' b'],
  ])('keeps the brackets of an address that %s', (_, href, after) => {
    const doc = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'text', text: href, marks: [{ type: 'link', attrs: { href } }] }, { type: 'text', text: after }] }],
    }
    expect(writeMarkdown(doc)).toBe(`[${href}](${href})${after}`)
  })

  it('writes the address after words that no link label can hold', () => {
    const doc = { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'note [1]', marks: [{ type: 'link', attrs: { href: 'https://example.com/a' } }] }] }] }
    expect(writeMarkdown(doc)).toBe('note [1] (https://example.com/a)')
  })

  it('keeps a mark around words and not the spaces beside them', () => {
    const doc = { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'a ' }, { type: 'text', text: 'b ', marks: [{ type: 'italic' }] }, { type: 'text', text: 'c' }] }] }
    expect(writeMarkdown(doc)).toBe('a *b* c')
  })
})

describe('a block the person did not change is saved byte for byte', () => {
  const STORED = '## Scope ##\n\n\n* one\n* two\n\n***\nafter the rule\n\n\n\n| a |\n| - |\n\n1) first\n1) second\n\n~~~\nx\n~~~'

  it('gives back exactly what was stored when nothing changed', () => {
    for (const md of [STORED, `${STORED}\n`, '\n\nstarts late', 'one\r\ntwo\r\n\r\nthree', '```\nnever closed', '- a\n  ```\n  open\n- b']) {
      expect(keepSource(md, readMarkdown(md))).toBe(md)
    }
  })

  it('keeps the stored bytes and the blank lines when a paragraph is added at the end', () => {
    expect(edited(STORED, appendParagraph('new'))).toBe(`${STORED}\n\nnew`)
  })

  it('keeps the rest when a block in the middle is edited', () => {
    expect(edited(STORED, typeAfter('after the rule', '!'))).toBe(STORED.replace('after the rule', 'after the rule!'))
  })

  it('keeps the rest when a block is deleted', () => {
    const cut = (state: EditorState) => {
      const from = at(state, 'after the rule') - 1
      return state.tr.delete(from, from + state.doc.nodeAt(from)!.nodeSize)
    }
    expect(edited(STORED, cut)).toBe(STORED.replace('after the rule\n', ''))
  })

  it('closes an open fence when something is added after it', () => {
    expect(edited('```\nnever closed', appendParagraph('new'))).toBe('```\nnever closed\n```\n\nnew')
  })
})

describe('an edited block keeps its other text', () => {
  it.each([
    ['one item of a starred list', '* a ~~x~~\n* b\n* R&D <y>', 'b', '* a ~~x~~\n* b!\n* R&D <y>'],
    ['one line of a paragraph', '_a_ [x](https://example.com/x)\nmiddle\n**[y](https://example.com/y)** and [**z**](https://example.com/z)', 'middle', '_a_ [x](https://example.com/x)\nmiddle!\n**[y](https://example.com/y)** and [**z**](https://example.com/z)'],
    ['one step of a list numbered all ones', '1. a\n1. b\n1. c', 'b', '1. a\n1. b!\n1. c'],
    ['one step with a paren', '3)  a\n4)  b', 'b', '3)  a\n4)  b!'],
    ['one task with a capital X', '- [X] a\n- [ ] b', 'b', '- [X] a\n- [ ] b!'],
    ['a nested item indented four', '- a\n    - b\n    - c\n- d', 'c', '- a\n    - b\n    - c!\n- d'],
    ['one line of a quote', '>a\n>b', 'b', '>a\n>b!'],
    ['one line of code', '```ts title\nlet a\nlet b\n```', 'let b', '```ts title\nlet a\nlet b!\n```'],
  ])('%s', (_, md, word, saved) => {
    expect(edited(md, typeAfter(word, '!'))).toBe(saved)
  })

  it('keeps the other lines when a task is ticked', () => {
    const tick = (state: EditorState) => state.tr.setNodeMarkup(at(state, 'b') - 2, null, { checked: true })
    expect(edited('* [ ] a ~~x~~\n* [ ] b', tick)).toBe('* [ ] a ~~x~~\n* [x] b')
  })

  it('keeps four-space nesting when an item is added under it', () => {
    const md = '- a\n    - b'
    let state = EditorState.create({ doc: checked(readMarkdown(md)) })
    state = state.apply(state.tr.setSelection(TextSelection.create(state.doc, at(state, 'b') + 1)))
    expect(splitListItem(state.schema.nodes.listItem!)(state, (tr) => (state = state.apply(tr)))).toBe(true)
    state = state.apply(state.tr.insertText('c'))
    expect(keepSource(md, state.doc.toJSON())).toBe('- a\n    - b\n    - c')
  })
})

describe('a change to the shape of a list leaves the other blocks as stored', () => {
  const around = (list: string) => `## Scope ##\n\n${list}\n\n| a |\n| - |\n\n***`
  const run = (md: string, word: string, command: Command) => {
    let state = EditorState.create({ doc: checked(readMarkdown(md)) })
    state = state.apply(state.tr.setSelection(TextSelection.create(state.doc, at(state, word))))
    expect(command(state, (tr) => (state = state.apply(tr)))).toBe(true)
    return keepSource(md, state.doc.toJSON())
  }
  const item = () => schema.nodes.listItem!

  it('when an item is indented', () => {
    expect(run(around('* one\n* two\n* three'), 'two', sinkListItem(item()))).toBe(around('* one\n  * two\n* three'))
  })

  it('when an item is outdented', () => {
    expect(run(around('* one\n    * two\n* three'), 'two', liftListItem(item()))).toBe(around('* one\n* two\n* three'))
  })

  it('when a line of code is indented', () => {
    const md = around('```\nif x\ny\n```')
    expect(edited(md, (state) => state.tr.insertText('  ', at(state, 'y')))).toBe(around('```\nif x\n  y\n```'))
  })
})

describe('empty things reload as what they were', () => {
  const only = (content: JSONContent) => writeMarkdown({ type: 'doc', content: [content] })
  const item = (type: string, text?: string): JSONContent => ({ type, content: [{ type: 'paragraph', ...(text ? { content: [{ type: 'text', text }] } : {}) }] })

  it('keeps a task left empty on the last line a task, after the server has trimmed it', () => {
    const md = only({ type: 'taskList', content: [item('taskItem', 'a'), item('taskItem')] })
    expect(parseMarkdown(md.trim())).toMatchObject([{ t: 'tasks', items: [{ checked: false }, { checked: false, children: [] }] }])
    expect(rewrite(md.trim())).toBe(md)
  })

  it.each(['bulletList', 'orderedList'])('keeps a lone empty %s item a list', (list) => {
    const md = only({ type: list, content: [item('listItem')] })
    const [block] = parseMarkdown(md.trim())
    expect(block).toMatchObject({ t: list === 'bulletList' ? 'ul' : 'ol', items: [[]] })
    expect(readMarkdown(md.trim()).content![0]!.type).toBe(list)
  })

  it('keeps a task with a line break one task', () => {
    const doc = { type: 'doc', content: [{ type: 'taskList', content: [{ type: 'taskItem', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'one' }, { type: 'hardBreak' }, { type: 'text', text: 'two' }] }] }] }] }
    const md = writeMarkdown(doc)
    expect(md).toBe('- [ ] one\n  two')
    expect(parseMarkdown(md)).toMatchObject([{ t: 'tasks', items: [{ children: [{ t: 'text', text: 'one' }, { t: 'br' }, { t: 'text', text: 'two' }] }] }])
  })

  it.each(['>', '> ', '- a\n  >', '```', '- ', '1. ', '- [ ] ', '# ', '', '\n\n'])('makes a valid document of %j', (md) => {
    checked(readMarkdown(md))
  })
})

describe('pasted Markdown', () => {
  it('keeps the text of a table', () => {
    const table = '| a | b |\n| - | - |\n| 1 | 2 |'
    const paste = (state: EditorState) => state.tr.replaceWith(at(state, 'x') + 1, at(state, 'x') + 1, readMarkdown(table).content![0]!.content!.map((n) => state.schema.nodeFromJSON(n)))
    expect(edited('x', paste)).toBe(`x${table}`)
  })
})

describe('typing onto the end of an address moves the link with it', () => {
  const STORED = '* one\n\nsee https://example.com/a\n\n* two'

  it.each([
    ['more of the address', 'bc'],
    ['a full stop, which is not part of it', '.'],
  ])('saves %s as typed', (_, typed) => {
    expect(edited(STORED, typeAfter('https://example.com/a', typed))).toBe(`* one\n\nsee https://example.com/a${typed}\n\n* two`)
  })

  it('keeps the target of a label shorter than its address', () => {
    const md = 'see [https://example.com](https://example.com/a) now'
    expect(edited(md, typeAfter('now', '!'))).toBe(`${md}!`)
  })

  it('keeps the brackets of an address that is bold in part', () => {
    const link = { type: 'link', attrs: { href: 'https://example.com/ab' } }
    const doc = {
      type: 'doc',
      content: [{ type: 'paragraph', content: [{ type: 'text', text: 'https://example.com/a', marks: [link] }, { type: 'text', text: 'b', marks: [{ type: 'bold' }, link] }] }],
    }
    expect(writeMarkdown(doc)).toBe('[https://example.com/a**b**](https://example.com/ab)')
  })
})

describe('an indented paragraph after a list stays outside it', () => {
  const outline = (doc: JSONContent) => doc.content!.map((node) => node.type)

  it.each([
    ['  - w\n  *it*', 'w', '  - w!\n  *it*'],
    ['\t- *it*\n    &nbsp;', 'it', '\t- *it!*\n    &nbsp;'],
    ['R&D a<b\n  - \n\n  end', 'a<b', 'R&D a<b!\n  - \n\n  end'],
    ['  - w\n  *it*', 'it', '  - w\n  *it!*'],
    ['R&D a<b\n  - \n\n  end', 'end', 'R&D a<b\n  - \n\n  end!'],
  ])('after an edit of %j at %j', (md, word, saved) => {
    expect(edited(md, typeAfter(word, '!'))).toBe(saved)
    expect(outline(readMarkdown(saved))).toEqual(outline(readMarkdown(md)))
  })

  it.each(['  - w\n  *it*', '\t- *it*\n    &nbsp;', 'R&D a<b\n  - \n\n  end'])('is written outside it from %j', (md) => {
    expect(outline(readMarkdown(rewrite(md)))).toEqual(outline(readMarkdown(md)))
  })

  it('does not turn a bullet of dashes into a rule', () => {
    expect(rewrite('* ---')).toBe('* ---')
    expect(edited('* ---\n\n  ```', typeAfter('---', 'x'))).toBe('* ---x\n\n  ```')
  })

  it('keeps the other lines when a space is typed where the writer cannot put it', () => {
    const saved = edited('  * w\n  end', (state) => state.tr.insertText(' ', at(state, 'end') - 2).insertText('!', at(state, 'end') + 4))
    expect(saved.startsWith('  * w\n')).toBe(true)
    expect(outline(readMarkdown(saved))).toEqual(['bulletList', 'paragraph'])
  })
})
