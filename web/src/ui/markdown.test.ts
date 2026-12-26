import { describe, expect, it } from 'vitest'
import { type Block, type Inline, parseMarkdown } from './markdown'

describe('parseMarkdown', () => {
  it('splits paragraphs on blank lines and keeps single line breaks', () => {
    expect(parseMarkdown('one\ntwo\n\nthree')).toEqual([
      { t: 'p', children: [{ t: 'text', text: 'one' }, { t: 'br' }, { t: 'text', text: 'two' }] },
      { t: 'p', children: [{ t: 'text', text: 'three' }] },
    ])
  })

  it('reads bold, italic, code and safe links inline', () => {
    const [p] = parseMarkdown('a **b** *c* `d` [e](https://x.test)')
    expect(p).toMatchObject({
      t: 'p',
      children: [
        { t: 'text', text: 'a ' },
        { t: 'strong', children: [{ t: 'text', text: 'b' }] },
        { t: 'text', text: ' ' },
        { t: 'em', children: [{ t: 'text', text: 'c' }] },
        { t: 'text', text: ' ' },
        { t: 'code', text: 'd' },
        { t: 'text', text: ' ' },
        { t: 'link', href: 'https://x.test', children: [{ t: 'text', text: 'e' }] },
      ],
    })
  })

  it('does not turn a script link into a link', () => {
    const [p] = parseMarkdown('[x](javascript:alert(1))')
    expect(JSON.stringify(p)).not.toContain('"link"')
  })

  it('finds mentions by member id', () => {
    const [p] = parseMarkdown('ping @{m_abc12} now')
    expect(p).toMatchObject({
      children: [{ t: 'text', text: 'ping ' }, { t: 'mention', id: 'm_abc12' }, { t: 'text', text: ' now' }],
    })
  })

  it('reads bullet and numbered lists', () => {
    expect(parseMarkdown('- a\n- b')).toEqual([
      { t: 'ul', items: [[{ t: 'text', text: 'a' }], [{ t: 'text', text: 'b' }]] },
    ])
    expect(parseMarkdown('1. a\n2. b')[0]).toMatchObject({ t: 'ol' })
  })

  it('keeps the number a numbered list starts at', () => {
    expect(parseMarkdown('5. a\n6. b')).toEqual([{ t: 'ol', start: 5, items: [text('a'), text('b')] }])
    expect(parseMarkdown('5) a')).toEqual([{ t: 'ol', start: 5, items: [text('a')] }])
    expect(parseMarkdown('1. a')).toEqual([{ t: 'ol', start: 1, items: [text('a')] }])
  })

  it('keeps the start of a numbered list nested in another', () => {
    expect(parseMarkdown('- a\n  5. b')).toEqual([{ t: 'ul', items: [text('a')], nested: [[{ t: 'ol', start: 5, items: [text('b')] }]] }])
  })

  const text = (t: string) => [{ t: 'text' as const, text: t }]
  const paragraph = (t: string) => ({ t: 'p' as const, children: text(t) })

  it('keeps tasks nested under a task, as deep as they go', () => {
    expect(parseMarkdown('- [ ] a\n  - [x] b\n    - [ ] c\n- [ ] d')).toEqual([
      {
        t: 'tasks',
        items: [
          {
            checked: false,
            children: text('a'),
            nested: [{ t: 'tasks', items: [{ checked: true, children: text('b'), nested: [{ t: 'tasks', items: [{ checked: false, children: text('c') }] }] }] }],
          },
          { checked: false, children: text('d') },
        ],
      },
    ])
  })

  it('nests bullets, numbers and tasks in one another', () => {
    expect(parseMarkdown('- [ ] a\n  - b\n  - [ ] c\n1. d\n   - e')).toEqual([
      {
        t: 'tasks',
        items: [
          {
            checked: false,
            children: text('a'),
            nested: [
              { t: 'ul', items: [text('b')] },
              { t: 'tasks', items: [{ checked: false, children: text('c') }] },
            ],
          },
        ],
      },
      { t: 'ol', start: 1, items: [text('d')], nested: [[{ t: 'ul', items: [text('e')] }]] },
    ])
  })

  it('keeps a code block and a second paragraph inside their item', () => {
    expect(parseMarkdown('- [ ] a\n  ```\n    x\n\n  y\n  ```\n\n  more\n\n- [ ] b')).toEqual([
      { t: 'tasks', items: [{ checked: false, children: text('a'), nested: [{ t: 'pre', text: '  x\n\ny' }, paragraph('more')] }] },
      { t: 'tasks', items: [{ checked: false, children: text('b') }] },
    ])
  })

  it('reads an indented line right under an item as more of that item', () => {
    expect(parseMarkdown('- a\n  b')).toEqual([{ t: 'ul', items: [[...text('a'), { t: 'br' }, ...text('b')]] }])
  })

  it('shows an empty item that has children as empty, not as the mark it is written with', () => {
    expect(parseMarkdown('- [ ] a\n  - &nbsp;\n    - b')[0]).toMatchObject({ items: [{ nested: [{ t: 'ul', items: [[]] }] }] })
  })

  it('keeps a fenced block verbatim, with no inline parsing inside', () => {
    expect(parseMarkdown('```\n**x** @{m_1}\n```')).toEqual([{ t: 'pre', text: '**x** @{m_1}' }])
  })

  it('reads headings and quotes', () => {
    expect(parseMarkdown('## Title')[0]).toMatchObject({ t: 'h', level: 2 })
    expect(parseMarkdown('> said')[0]).toMatchObject({ t: 'quote' })
  })

  it('gives no blocks for empty text', () => {
    expect(parseMarkdown('  \n ')).toEqual([])
  })

  it('reads a checklist with its checked state', () => {
    expect(parseMarkdown('- [ ] one\n- [x] two')).toEqual([
      {
        t: 'tasks',
        items: [
          { checked: false, children: [{ t: 'text', text: 'one' }] },
          { checked: true, children: [{ t: 'text', text: 'two' }] },
        ],
      },
    ])
  })

  it('keeps the language of a fenced block', () => {
    expect(parseMarkdown('```ts\nlet a = 1\n```')).toEqual([{ t: 'pre', text: 'let a = 1', lang: 'ts' }])
  })

  it('reads a rule between blocks', () => {
    expect(parseMarkdown('a\n\n---\n\nb').map((b) => b.t)).toEqual(['p', 'hr', 'p'])
  })

  it('finds an issue key as a mention of that issue', () => {
    const [p] = parseMarkdown('blocked by ZIR-12, not (ZIR-3).')
    expect(p).toMatchObject({
      children: [
        { t: 'text', text: 'blocked by ' },
        { t: 'issue', key: 'ZIR-12' },
        { t: 'text', text: ', not (' },
        { t: 'issue', key: 'ZIR-3' },
        { t: 'text', text: ').' },
      ],
    })
  })

  it('leaves a key inside a word, a code span or a link label alone', () => {
    expect(JSON.stringify(parseMarkdown('xZIR-12 and `ZIR-12` and [ZIR-12](https://x.test)'))).not.toContain('"issue"')
  })
})

describe('bare URLs', () => {
  const link = (href: string) => ({ t: 'link', href, children: [{ t: 'text', text: href }] })

  it('turns an http or https address into a link with the full address as its text', () => {
    expect(parseMarkdown('see https://x.test/a?x=1 now')).toEqual([
      { t: 'p', children: [{ t: 'text', text: 'see ' }, link('https://x.test/a?x=1'), { t: 'text', text: ' now' }] },
    ])
    expect(parseMarkdown('http://x.test')).toEqual([{ t: 'p', children: [link('http://x.test')] }])
  })

  it('leaves trailing punctuation outside the link', () => {
    for (const mark of ['.', ',', ';', ':', '!', '?']) {
      expect(parseMarkdown(`see https://x.test/a${mark}`)).toEqual([
        { t: 'p', children: [{ t: 'text', text: 'see ' }, link('https://x.test/a'), { t: 'text', text: mark }] },
      ])
    }
  })

  it('leaves an unbalanced closing paren outside and keeps a balanced pair inside', () => {
    expect(parseMarkdown('(https://x.test/a)')).toEqual([
      { t: 'p', children: [{ t: 'text', text: '(' }, link('https://x.test/a'), { t: 'text', text: ')' }] },
    ])
    expect(parseMarkdown('https://x.test/a_(b)')).toEqual([{ t: 'p', children: [link('https://x.test/a_(b)')] }])
    expect(parseMarkdown('https://x.test/a_(b)).')).toEqual([
      { t: 'p', children: [link('https://x.test/a_(b)'), { t: 'text', text: ').' }] },
    ])
  })

  it('reads two URLs on one line', () => {
    expect(parseMarkdown('a https://x.test/one and http://y.test/two.')).toEqual([
      {
        t: 'p',
        children: [
          { t: 'text', text: 'a ' },
          link('https://x.test/one'),
          { t: 'text', text: ' and ' },
          link('http://y.test/two'),
          { t: 'text', text: '.' },
        ],
      },
    ])
  })

  it('does not autolink inside a code span, a code block or a link', () => {
    expect(parseMarkdown('`https://x.test/a`')).toEqual([{ t: 'p', children: [{ t: 'code', text: 'https://x.test/a' }] }])
    expect(parseMarkdown('```\nhttps://x.test/a\n```')).toEqual([{ t: 'pre', text: 'https://x.test/a' }])
    expect(parseMarkdown('[https://x.test/a](https://y.test)')).toEqual([
      { t: 'p', children: [{ t: 'link', href: 'https://y.test', children: [{ t: 'text', text: 'https://x.test/a' }] }] },
    ])
  })

  it('keeps an issue key inside a URL as part of the link', () => {
    expect(parseMarkdown('https://x.test/issue/ZIR-12')).toEqual([{ t: 'p', children: [link('https://x.test/issue/ZIR-12')] }])
  })

  it('does not autolink www addresses, bare emails or other schemes', () => {
    for (const text of ['www.x.test', 'me@x.test', 'ftp://x.test/a', 'mailto:me@x.test', 'xhttps://x.test/a']) {
      expect(JSON.stringify(parseMarkdown(text))).not.toContain('"link"')
    }
  })
})

describe('pictures and video from our own files', () => {
  const url = '/api/files/a_ef1a8a4c6ae9/shot-one.png'

  it('turns an image of one of our files into a file, with its own alt text', () => {
    expect(parseMarkdown(`![shot one](${url})`)).toEqual([{ t: 'p', children: [{ t: 'file', id: 'a_ef1a8a4c6ae9', alt: 'shot one' }] }])
  })

  it('keeps the text around it and the rest of the line', () => {
    const [p] = parseMarkdown(`before ![x](${url}) **after**`)
    expect(p).toMatchObject({
      children: [{ t: 'text', text: 'before ' }, { t: 'file', id: 'a_ef1a8a4c6ae9' }, { t: 'text', text: ' ' }, { t: 'strong' }],
    })
  })

  it('an image from anywhere else is a plain link, so nothing is fetched on its own', () => {
    expect(parseMarkdown('![cat](https://x.test/cat.png)')).toEqual([
      { t: 'p', children: [{ t: 'link', href: 'https://x.test/cat.png', children: [{ t: 'text', text: 'cat' }] }] },
    ])
    expect(parseMarkdown('![](https://x.test/cat.png)')).toEqual([
      { t: 'p', children: [{ t: 'link', href: 'https://x.test/cat.png', children: [{ t: 'text', text: 'https://x.test/cat.png' }] }] },
    ])
  })

  it('an image that looks like ours on another host is a plain link too', () => {
    const [p] = parseMarkdown('![x](https://evil.test/api/files/a_ef1a8a4c6ae9/x.png)')
    expect(p).toMatchObject({ children: [{ t: 'link' }] })
  })

  it('an image with an unsafe address stays text', () => {
    expect(parseMarkdown('![x](javascript:alert(1))')).toEqual([{ t: 'p', children: [{ t: 'text', text: '![x](javascript:alert(1))' }] }])
  })

  it('a link to one of our files is still a link, not a picture', () => {
    const [p] = parseMarkdown(`[report](/api/files/a_ef1a8a4c6ae9/report.pdf)`)
    expect(p).toMatchObject({ children: [{ t: 'link', href: '/api/files/a_ef1a8a4c6ae9/report.pdf' }] })
  })
})


describe('tasks and steps under a numbered step', () => {
  /** The text of every list item, after how deep it sits. */
  const outline = (blocks: Block[], depth = 0): string[] =>
    blocks.flatMap((block) => {
      const items: [Inline[], Block[]][] =
        block.t === 'tasks'
          ? block.items.map((item) => [item.children, item.nested ?? []])
          : block.t === 'ul' || block.t === 'ol'
            ? block.items.map((item, i) => [item, block.nested?.[i] ?? []])
            : []
      return items.flatMap(([children, nested]) => [
        `${depth} ${children.map((c) => (c.t === 'text' ? c.text : '')).join('')}`,
        ...outline(nested, depth + 1),
      ])
    })

  it.each([
    ['1. a\n   - [ ] b\n   - [ ] c', ['0 a', '1 b', '1 c']],
    ['10. a\n    - [ ] b\n    - [ ] c', ['0 a', '1 b', '1 c']],
    ['- [ ] a\n  1. b\n     - [ ] c\n     - [ ] d', ['0 a', '1 b', '2 c', '2 d']],
    ['1. a\n   - [ ] b\n     1. c\n2. d', ['0 a', '1 b', '2 c', '0 d']],
    ['- [ ] a\n\n  9. b', ['0 a', '1 b']],
  ])('are read at the depth they were written: %j', (md, items) => {
    expect(outline(parseMarkdown(md))).toEqual(items)
  })
})

describe('parseMarkdown tables', () => {
  const words = (s: string) => (s ? [{ t: 'text', text: s }] : [])
  const row = (...cells: string[]) => cells.map(words)
  const table = (head: string[], rows: string[][], align = head.map(() => null as string | null)) => ({
    t: 'table',
    align,
    head: row(...head),
    rows: rows.map((r) => row(...r)),
  })

  it('reads a header, a delimiter row and body rows, with inline Markdown in the cells', () => {
    const src = '| Key | Owner | Issues |\n|---|---|---|\n| `ADA` | Ada | 31 |\n| **BOB** | @{m_1} | ZIR-4 |'
    expect(parseMarkdown(src)).toEqual([
      {
        t: 'table',
        align: [null, null, null],
        head: row('Key', 'Owner', 'Issues'),
        rows: [
          [[{ t: 'code', text: 'ADA' }], words('Ada'), words('31')],
          [[{ t: 'strong', children: words('BOB') }], [{ t: 'mention', id: 'm_1' }], [{ t: 'issue', key: 'ZIR-4' }]],
        ],
      },
    ])
  })

  it('takes the leading and trailing pipes as optional', () => {
    expect(parseMarkdown('a | b\n--- | ---\n1 | 2')).toEqual([table(['a', 'b'], [['1', '2']])])
    expect(parseMarkdown('| a |\n|---|\n| 1 |')).toEqual([table(['a'], [['1']])])
  })

  it('reads the alignment of each column', () => {
    expect(parseMarkdown('|a|b|c|d|\n|---|:--|:-:|--:|')).toEqual([table(['a', 'b', 'c', 'd'], [], [null, 'left', 'center', 'right'])])
  })

  it('takes an escaped pipe and a pipe inside code as part of the cell', () => {
    expect(parseMarkdown('| a | b |\n|---|---|\n| x \\| y | `p | q` `r \\| s` |')).toEqual([
      {
        t: 'table',
        align: [null, null],
        head: row('a', 'b'),
        rows: [[words('x | y'), [{ t: 'code', text: 'p | q' }, { t: 'text', text: ' ' }, { t: 'code', text: 'r | s' }]]],
      },
    ])
  })

  it('keeps an empty cell, pads a short row and widens for a long one', () => {
    expect(parseMarkdown('| a | b |\n|:-:|---|\n|  | 2 |\n| 1 |\n| 1 | 2 | 3 |')).toEqual([
      table(
        ['a', 'b', ''],
        [
          ['', '2', ''],
          ['1', '', ''],
          ['1', '2', '3'],
        ],
        ['center', null, null],
      ),
    ])
  })

  it('leaves text with pipes and no delimiter row, or one of another size, as text', () => {
    for (const src of ['a | b\nc | d', '| a | b |\n|---|', '| a |\n|---|---|', '| a | b |\n| x | --- |', 'a\n---|---', '|\n|']) {
      expect(parseMarkdown(src).map((b) => b.t)).not.toContain('table')
    }
  })

  it('starts right after a paragraph line and ends at a line with no pipe, a blank line or another block', () => {
    const t = table(['a', 'b'], [['1', '2']])
    const src = 'Here:\n| a | b |\n|---|---|\n| 1 | 2 |'
    expect(parseMarkdown(`${src}\nafter`)).toEqual([{ t: 'p', children: words('Here:') }, t, { t: 'p', children: words('after') }])
    for (const next of ['\n| c | d |', '- c | d', '1. c | d', '> c | d', '## c | d', '```\nc | d\n```', '---']) {
      const blocks = parseMarkdown(`${src}\n${next}`)
      expect(blocks[1]).toEqual(t)
      expect(blocks).toHaveLength(3)
    }
  })

  it('puts a table indented under a list item under that item', () => {
    expect(parseMarkdown('- item\n\n  | a | b |\n  |---|---|\n  | 1 | 2 |')).toEqual([
      { t: 'ul', items: [words('item')], nested: [[table(['a', 'b'], [['1', '2']])]] },
    ])
  })

  it('keeps a fenced table as code', () => {
    expect(parseMarkdown('```\n| a |\n|---|\n```')).toEqual([{ t: 'pre', text: '| a |\n|---|' }])
  })

  const sized = (columns: number, rows: number) =>
    [`${'h|'.repeat(columns)}`, `${'-|'.repeat(columns)}`, ...Array<string>(rows).fill('x|')].join('\n')
  const types = (src: string) => parseMarkdown(src).map((b) => b.t)

  it('takes a table of 50 columns or 5000 cells', () => {
    for (const src of [sized(50, 0), sized(50, 99), sized(1, 4999)]) expect(types(src)).toEqual(['table'])
  })

  it('leaves a table over either limit as text, all of it', () => {
    const widened = `a|b\n-|-\n${'x|'.repeat(51)}`
    const inner = `${sized(51, 0)}\nc|d\n-|-\n1|2`
    for (const src of [sized(51, 0), sized(50, 100), sized(1, 5000), widened, inner]) expect(types(src)).toEqual(['p'])
  })

  it('shares the 5000 cells among the tables of one text, nested ones too', () => {
    const half = sized(50, 49)
    const one = sized(1, 0)
    expect(types([half, half, one].join('\n\n'))).toEqual(['table', 'table', 'p'])
    // A table that does not fit leaves the rest of the budget to a later one that does.
    expect(types([sized(50, 98), sized(50, 1), sized(25, 1)].join('\n\n'))).toEqual(['table', 'p', 'table'])
    const listed = `- item\n\n${sized(50, 99).replace(/^/gm, '  ')}`
    expect(types(`${listed}\n\n${one}`)).toEqual(['ul', 'p'])
  })

  it('reads a huge table as text quickly', () => {
    const src = `${sized(2000, 1000)}\n${'a|b\n-|-\n'.repeat(2000)}`
    const start = performance.now()
    expect(types(src)).toEqual(['p'])
    expect(performance.now() - start).toBeLessThan(1000)
  })
})
