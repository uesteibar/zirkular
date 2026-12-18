import { MarkdownManager } from '@tiptap/markdown'
import { describe, expect, it } from 'vitest'
import { descriptionExtensions } from './extensions'
import { inlineOnly } from './paste'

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
