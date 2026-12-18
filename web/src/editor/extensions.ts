import { Extension, InputRule, Node } from '@tiptap/core'
import { Markdown } from '@tiptap/markdown'
import { Placeholder } from '@tiptap/extensions'
import StarterKit from '@tiptap/starter-kit'
import { DESCRIPTION_PLACEHOLDER } from './placeholder'
import { typedLink, type TypedLink } from './links'

export const MENTION_NODE = 'mention'
const HEADING_LEVELS: (1 | 2 | 3 | 4)[] = [1, 2, 3, 4]
const MENTION = /^@\{(\w+)\}/

/** `@{id}` in the stored Markdown: an atom in the editor, the same text going back out. */
export const MentionNode = Node.create({
  name: MENTION_NODE,
  group: 'inline',
  inline: true,
  atom: true,
  selectable: true,
  addAttributes: () => ({ id: { default: '' } }),
  parseHTML: () => [{ tag: 'span[data-mention]' }],
  renderHTML: ({ node }) => ['span', { 'data-mention': node.attrs.id }, `@{${node.attrs.id}}`],
  markdownTokenName: MENTION_NODE,
  markdownTokenizer: {
    name: MENTION_NODE,
    level: 'inline',
    start: (src) => src.indexOf('@{'),
    tokenize: (src) => {
      const m = MENTION.exec(src)
      return m ? { type: MENTION_NODE, raw: m[0], id: m[1] } : undefined
    },
  },
  parseMarkdown: (token) => ({ type: MENTION_NODE, attrs: { id: (token as unknown as { id: string }).id } }),
  renderMarkdown: (node) => `@{${node.attrs?.id}}`,
})

/** Typing `[text](url)` turns into the link as the closing parenthesis goes in. */
export const TypedLinks = Extension.create({
  name: 'typedLinks',
  addInputRules() {
    return [
      new InputRule({
        find: (before) => {
          const link = typedLink(before)
          return link && { index: before.length - link.length, text: before.slice(before.length - link.length), data: { link } }
        },
        handler: ({ state, range, match }) => {
          const { link } = (match as unknown as { data: { link: TypedLink } }).data
          const mark = state.schema.marks.link!.create({ href: link.href })
          state.tr.replaceWith(range.from, range.to, state.schema.text(link.text, [mark])).removeStoredMark(mark)
        },
      }),
    ]
  },
})

/** What the app's Markdown subset can say, and nothing more: no strike, underline or rules. */
export const descriptionExtensions = () => [
  StarterKit.configure({
    heading: { levels: HEADING_LEVELS },
    horizontalRule: false,
    strike: false,
    underline: false,
    link: { openOnClick: false, autolink: true, HTMLAttributes: { target: '_blank', rel: 'noreferrer noopener' } },
  }),
  Markdown,
  MentionNode,
  TypedLinks,
  Placeholder.configure({ placeholder: DESCRIPTION_PLACEHOLDER }),
]
