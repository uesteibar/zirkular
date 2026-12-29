import { parseMarkdown, type Block, type Inline } from './markdown'

type NameOf = (id: string) => string | undefined

const oneLine = (text: string) => text.replace(/\s+/g, ' ').trim()

/** The Markdown of a comment as one line of plain words: marks removed, mentions as `@Name`. */
export const plainText = (src: string, nameOf: NameOf): string => oneLine(plainLines(src, nameOf))

/** Markdown in plain words, with a line for each line of a text or a list, and one for a whole table or code block. */
export function plainLines(src: string, nameOf: NameOf): string {
  const inline = (parts: Inline[]): string =>
    parts
      .map((p): string => {
        switch (p.t) {
          case 'text':
          case 'code':
            return p.text
          case 'br':
            return '\n'
          case 'strong':
          case 'em':
          case 'link':
            return inline(p.children)
          case 'mention':
            return `@${nameOf(p.id) ?? p.id}`
          case 'issue':
            return p.key
          case 'file':
            return ` ${p.alt} `
        }
      })
      .join('')
  const withNested = (own: Inline[], nested: Block[] = []): string => [inline(own), ...nested.map(block)].join('\n')
  const block = (b: Block): string => {
    switch (b.t) {
      case 'p':
      case 'h':
      case 'quote':
        return inline(b.children)
      case 'ul':
      case 'ol':
        return b.items.map((i, k) => withNested(i, b.nested?.[k])).join('\n')
      case 'tasks':
        return b.items.map((i) => withNested(i.children, i.nested)).join('\n')
      case 'pre':
        return oneLine(b.text)
      case 'table':
        return [b.head, ...b.rows].flat().map(inline).join(' ')
      case 'hr':
        return ''
    }
  }
  return parseMarkdown(src).map(block).join('\n').split('\n').map(oneLine).filter(Boolean).join('\n')
}
