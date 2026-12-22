import { getSchema, type JSONContent } from '@tiptap/core'
import { MarkdownManager } from '@tiptap/markdown'
import { Marked, type marked } from 'marked'
import { describe, expect, it } from 'vitest'
import { descriptionExtensions } from './extensions'
import { parseMarkdown } from '../ui/markdown'

const manager = () => new MarkdownManager({ extensions: descriptionExtensions(), marked: new Marked() as unknown as typeof marked })
const schema = getSchema(descriptionExtensions())
/** The document with the schema's defaults filled in, so that what was built and what was read compare. */
const tree = (doc: JSONContent) => schema.nodeFromJSON(doc).toJSON() as JSONContent

const LISTS = ['taskList', 'bulletList', 'orderedList'] as const
type ListType = (typeof LISTS)[number]
const DEPTH = 3
const DOCUMENTS = 3000
/** Past nine, so that a numbered marker is sometimes a column wider. */
const LONG_LIST_START = 9

/** Mulberry32: the same documents on every run. */
function random(seed: number) {
  return (below: number) => {
    seed = (seed + 0x6d2b79f5) | 0
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return (((t ^ (t >>> 14)) >>> 0) % below)
  }
}

function build(pick: (below: number) => number) {
  let words = 0
  const list = (type: ListType, depth: number): JSONContent => ({
    type,
    ...(type === 'orderedList' && pick(5) === 0 ? { attrs: { start: LONG_LIST_START } } : {}),
    content: Array.from({ length: 1 + pick(3) }, () => ({
      type: type === 'taskList' ? 'taskItem' : 'listItem',
      ...(type === 'taskList' ? { attrs: { checked: pick(2) === 1 } } : {}),
      content: [{ type: 'paragraph', content: [{ type: 'text', text: `w${words++}` }] }, ...(depth < DEPTH ? lists(pick(3), depth + 1) : [])],
    })),
  })
  /** Lists beside each other are of different kinds: two of a kind are written, and read, as one. */
  const lists = (count: number, depth: number) => {
    const left: ListType[] = [...LISTS]
    return Array.from({ length: Math.min(count, 2) }, () => list(left.splice(pick(left.length), 1)[0]!, depth))
  }
  return { type: 'doc', content: lists(1 + pick(2), 1) }
}

/** `marker text` of every item, indented by how deep it sits. */
function outline(node: JSONContent, depth = -1, marker = ''): string[] {
  if (node.type === 'paragraph') return [`${"  ".repeat(Math.max(0, depth))}${marker}${node.content?.map((c) => c.text).join('') ?? ''}`]
  const mark = node.type === 'taskList' ? '[] ' : node.type === 'bulletList' ? '- ' : node.type === 'orderedList' ? '1. ' : marker
  const deeper = node.type?.endsWith('Item') ? depth + 1 : depth
  return (node.content ?? []).flatMap((child) => outline(child, deeper, mark))
}

const read = (md: string) => outline(manager().parse(md))

describe('nested lists survive a write and a read', () => {
  it('for any mix of task, bulleted and numbered lists, three deep', () => {
    const m = manager()
    const pick = random(214)
    const differing: string[] = []
    for (let i = 0; i < DOCUMENTS; i++) {
      const doc = tree(build(pick))
      const md = m.serialize(doc)
      if (JSON.stringify(tree(m.parse(md))) !== JSON.stringify(doc)) differing.push(md)
    }
    differing.sort((a, b) => a.length - b.length)
    expect({ differing: differing.length, shortest: differing.slice(0, 5) }).toEqual({ differing: 0, shortest: [] })
  }, 60_000)

  it.each([
    ['tasks under a numbered step', '1. a\n   - [ ] b\n   - [ ] c', ['1. a', '  [] b', '  [] c']],
    ['tasks under a two-digit step', '10. a\n    - [ ] b\n    - [ ] c', ['1. a', '  [] b', '  [] c']],
    ['tasks under a step under a task', '- [ ] a\n  1. b\n     - [ ] c\n     - [ ] d', ['[] a', '  1. b', '    [] c', '    [] d']],
    ['a step under a task under a step', '1. a\n   - [ ] b\n     1. c\n2. d', ['1. a', '  [] b', '    1. c', '1. d']],
    ['a task list under an empty bullet', '- \n  - [ ] u', ['- ', '  [] u']],
    ['a task list under an empty step', '1. \n   - [ ] u', ['1. ', '  [] u']],
    ['a bullet under an empty task', '- [ ] \n  - u', ['[] ', '  - u']],
    ['a step starting past one under a task', '- [ ] a\n\n  9. b', ['[] a', '  1. b']],
    ['a bullet two spaces under a step', '1. a\n  - b', ['1. a', '  - b']],
    ['tasks two spaces under a step', '1. a\n  - [ ] b\n  - [ ] c', ['1. a', '  [] b', '  [] c']],
    ['a step starting past one straight under a step', '1. a\n   9. b', ['1. a', '  1. b']],
  ])('keeps %s as written', (_, md, items) => {
    const m = manager()
    expect(outline(m.parse(md))).toEqual(items)
    expect(read(m.serialize(m.parse(md)))).toEqual(items)
  })
})

describe('an item split just before a space', () => {
  const text = (t: string): JSONContent => ({ type: 'paragraph', content: [{ type: 'text', text: t }] })
  const item = (type: ListType, t: string, ...under: JSONContent[]): JSONContent => ({
    type,
    content: [{ type: type === 'taskList' ? 'taskItem' : 'listItem', content: [text(t), ...under] }],
  })

  it.each(LISTS)('keeps what is nested in a %s where it was', (type) => {
    const m = manager()
    for (const under of LISTS) {
      const doc = { type: 'doc', content: [item(type, ' split', item(under, 'child', item('bulletList', 'grandchild')))] }
      expect(outline(m.parse(m.serialize(tree(doc))))).toEqual(outline(doc).map((line) => line.replace(' split', 'split')))
    }
  })
})

describe('a wrapped line in an item', () => {
  it.each([
    '1. a\n   more\n2. b',
    '- a\n  more\n- b',
    '- [ ] a\n  more\n- [ ] b',
    '9. a\n   more\n10. b\n    more\n11. c',
    '- a\n  - b\n    more\n  - c\n- d',
    '1. a\n   1. b\n      more\n      again\n   2. c\n2. d',
    '- [ ] a\n  1. b\n     more\n  2. c',
  ])('is written under the item text and read back the same: %j', (md) => {
    const m = manager()
    const doc = m.parse(md)
    const written = m.serialize(doc)
    expect(written).toBe(md)
    expect(m.parse(written)).toEqual(doc)
    expect(parseMarkdown(written)).toHaveLength(1)
  })
})
