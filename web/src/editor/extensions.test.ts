import { MarkdownManager } from '@tiptap/markdown'
import { describe, expect, it } from 'vitest'
import { descriptionExtensions } from './extensions'

const manager = () => new MarkdownManager({ extensions: descriptionExtensions() })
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
})
