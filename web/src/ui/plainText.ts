import { parseMarkdown, type Block, type Inline } from './markdown'

/** The Markdown of a comment as one line of plain words: marks removed, mentions as `@Name`. */
export function plainText(src: string, nameOf: (id: string) => string | undefined): string {
  const inline = (parts: Inline[]): string =>
    parts
      .map((p): string => {
        switch (p.t) {
          case 'text':
          case 'code':
            return p.text
          case 'br':
            return ' '
          case 'strong':
          case 'em':
          case 'link':
            return inline(p.children)
          case 'mention':
            return `@${nameOf(p.id) ?? p.id}`
          case 'issue':
            return p.key
          case 'file':
            return p.alt
        }
      })
      .join('')
  const withNested = (own: Inline[], nested: Block[] = []): string => [inline(own), ...nested.map(block)].join(' ')
  const block = (b: Block): string => {
    switch (b.t) {
      case 'p':
      case 'h':
      case 'quote':
        return inline(b.children)
      case 'ul':
      case 'ol':
        return b.items.map((i, k) => withNested(i, b.nested?.[k])).join(' ')
      case 'tasks':
        return b.items.map((i) => withNested(i.children, i.nested)).join(' ')
      case 'pre':
        return b.text
      case 'table':
        return [b.head, ...b.rows].flat().map(inline).join(' ')
      case 'hr':
        return ''
    }
  }
  return parseMarkdown(src).map(block).join(' ').replace(/\s+/g, ' ').trim()
}
