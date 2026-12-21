import { MarkdownManager } from '@tiptap/markdown'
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
