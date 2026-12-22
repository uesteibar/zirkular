import { Extension, InputRule, Node, type JSONContent } from '@tiptap/core'
import { ListItem, OrderedList, TaskItem, TaskList } from '@tiptap/extension-list'
import { Markdown } from '@tiptap/markdown'
import { Plugin, type EditorState } from '@tiptap/pm/state'
import { Decoration, DecorationSet } from '@tiptap/pm/view'
import { Placeholder } from '@tiptap/extensions'
import StarterKit from '@tiptap/starter-kit'
import { DESCRIPTION_PLACEHOLDER } from './placeholder'
import { fileIdOfUrl } from '../replica/files'
import { tokenizeNumberedList } from './numberedList'
import { checklistMarker, typedLink, type TypedLink } from './links'

export const MENTION_NODE = 'mention'
const HEADING_LEVELS: (1 | 2 | 3 | 4)[] = [1, 2, 3, 4]
const MENTION = /^@\{(\w+)\}/

export const ISSUE_NODE = 'issueMention'
const ISSUE_KEY_AT_START = /^[A-Z][A-Z0-9]{1,9}-\d+(?![\w-])/
const ISSUE_KEY_ANYWHERE = /(?<![\w-])[A-Z][A-Z0-9]{1,9}-\d+(?![\w-])/
const ISSUE_KEY_THEN_SPACE = /(?<![\w-])([A-Z][A-Z0-9]{1,9}-\d+) $/

export const FILE_NODE = 'issueFile'
export const FILE_UPLOAD_NODE = 'fileUpload'
const IMAGE_AT_START = /^!\[([^\]\n]*)\]\(([^)\s]+)\)/

export type DescriptionOptions = {
  /** What an empty editor says. */
  placeholder?: string
  /** Whether a key like ZIR-12 names an issue: only those become mentions. Everything counts by default. */
  knownIssue?: (key: string) => boolean
}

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

/** An issue key in the stored Markdown (`ZIR-12`): an atom in the editor, the same bare key going back out. */
const issueMentionNode = (knownIssue: (key: string) => boolean) =>
  Node.create({
    name: ISSUE_NODE,
    group: 'inline',
    inline: true,
    atom: true,
    selectable: true,
    addAttributes: () => ({ key: { default: '' } }),
    parseHTML: () => [{ tag: 'span[data-issue]' }],
    renderHTML: ({ node }) => ['span', { 'data-issue': node.attrs.key }, node.attrs.key],
    markdownTokenName: ISSUE_NODE,
    markdownTokenizer: {
      name: ISSUE_NODE,
      level: 'inline',
      start: (src) => src.search(ISSUE_KEY_ANYWHERE),
      tokenize: (src) => {
        const m = ISSUE_KEY_AT_START.exec(src)
        return m && knownIssue(m[0]) ? { type: ISSUE_NODE, raw: m[0], key: m[0] } : undefined
      },
    },
    parseMarkdown: (token) => ({ type: ISSUE_NODE, attrs: { key: (token as unknown as { key: string }).key } }),
    renderMarkdown: (node) => String(node.attrs?.key),
    // A key typed and followed by a space turns into the mention.
    addInputRules() {
      return [
        new InputRule({
          find: ISSUE_KEY_THEN_SPACE,
          handler: ({ state, range, match }) => {
            const key = match[1]!
            if (!knownIssue(key)) return null
            state.tr.replaceWith(range.from, range.to, [this.type.create({ key }), state.schema.text(' ')])
          },
        }),
      ]
    },
  })

/**
 * `![alt](url)` of one of the issue's files: an atom in the editor, the same text going back out.
 * A picture from anywhere else stays the text it was: nothing the editor does may drop an address.
 */
export const IssueFileNode = Node.create({
  name: FILE_NODE,
  group: 'inline',
  inline: true,
  atom: true,
  selectable: true,
  addAttributes: () => ({ src: { default: '' }, alt: { default: '' } }),
  parseHTML: () => [{ tag: 'span[data-file]' }],
  renderHTML: ({ node }) => ['span', { 'data-file': node.attrs.src }, node.attrs.alt],
  markdownTokenName: FILE_NODE,
  markdownTokenizer: {
    name: FILE_NODE,
    level: 'inline',
    start: (src) => src.indexOf('!['),
    tokenize: (src) => {
      const m = IMAGE_AT_START.exec(src)
      if (!m) return undefined
      return fileIdOfUrl(m[2]!) ? { type: FILE_NODE, raw: m[0], alt: m[1], src: m[2] } : { type: 'text', raw: m[0], text: m[0] }
    },
  },
  parseMarkdown: (token) => {
    const t = token as unknown as { src: string; alt: string }
    return { type: FILE_NODE, attrs: { src: t.src, alt: t.alt } }
  },
  renderMarkdown: (node) => `![${node.attrs?.alt ?? ''}](${node.attrs?.src})`,
})

/** A file still going up, standing where it will appear. It is never written out: a save in the meantime holds nothing of it. */
export const FileUploadNode = Node.create({
  name: FILE_UPLOAD_NODE,
  group: 'inline',
  inline: true,
  atom: true,
  selectable: false,
  addAttributes: () => ({ token: { default: '' }, name: { default: '' } }),
  parseHTML: () => [],
  renderHTML: ({ node }) => ['span', { 'data-upload': node.attrs.token }, node.attrs.name],
  renderMarkdown: () => '',
})

/** What a list item with a child but no text of its own is written as: a bare marker would read as a heading underline. */
const EMPTY_ITEM = '&nbsp;'
const INLINE_NODES = new Set(['text', 'hardBreak', MENTION_NODE, ISSUE_NODE, FILE_NODE])

/**
 * A list item as the schema wants it, starting with a paragraph. The stock parsers can leave text after a sub-list
 * bare, give an empty numbered item nothing at all, and read the mark of an empty item back as that literal text.
 */
function validItem(item: JSONContent): JSONContent {
  const content: JSONContent[] = []
  let loose: JSONContent[] | null = null
  for (const child of item.content ?? []) {
    if (!INLINE_NODES.has(child.type!)) {
      content.push(child.type === 'blockquote' && !child.content?.length ? { ...child, content: [{ type: 'paragraph' }] } : child)
      loose = null
    } else if (loose) loose.push(child)
    else content.push({ type: 'paragraph', content: (loose = [child]) })
  }
  const first = content[0]
  if (first?.type !== 'paragraph') content.unshift({ type: 'paragraph' })
  else if (first.content?.length === 1 && first.content[0]!.text === EMPTY_ITEM) delete first.content
  return { ...item, content }
}

const BULLET_ITEM = 'listItem'
const TASK_ITEM = 'taskItem'

type Parse = (...args: unknown[]) => JSONContent
type Render = (...args: unknown[]) => string
/** A marker with nothing after it on its line. */
const BARE_FIRST_LINE = /^\S+ (?=\n)/
/** Blanks ahead of an item's text, left by splitting before a space: they would move where its children must start. */
const BLANKS_AFTER_MARKER = /^(\S+ )[ \t]+/
const MARKER_PREFIX = /^\S+ /
/** A line break with text after it: the line must start under the item's text, or it leaves the list. */
const WRAPPED_LINE = /\n(?=.)/g
const ListItemNode = ListItem.extend({
  parseMarkdown: (token, helpers) => {
    const item = (ListItem.config.parseMarkdown as Parse)(token, helpers)
    return item.type ? validItem(item) : item
  },
  // Tiptap marks an empty item that has children only when it is nested; at the margin it needs the mark too.
  renderMarkdown: (node, h, ctx) => {
    let written = (ListItem.config.renderMarkdown as Render)(node, h, ctx)
    const text = h.renderChildren(node.content?.slice(0, 1) ?? [])
    const column = ' '.repeat(MARKER_PREFIX.exec(written)?.[0].length ?? 0)
    written = written.replace(text, () => text.replace(WRAPPED_LINE, `\n${column}`))
    return written.replace(BLANKS_AFTER_MARKER, '$1').replace(BARE_FIRST_LINE, `$&${EMPTY_ITEM}`)
  },
})
const orderedTokenizer = OrderedList.config.markdownTokenizer!
// Numbered lists build their items themselves.
const OrderedListNode = OrderedList.extend({
  // Lettered and roman lists are left to Tiptap's reader.
  markdownTokenizer: {
    ...orderedTokenizer,
    tokenize: (src, tokens, lexer) => tokenizeNumberedList(src, tokens, lexer) ?? orderedTokenizer.tokenize(src, tokens, lexer),
  },
  parseMarkdown: (token, helpers) => {
    const list = (OrderedList.config.parseMarkdown as Parse)(token, helpers)
    return list.type ? { ...list, content: list.content?.map(validItem) } : list
  },
  // Only a list starting at 1 may follow a line of text directly: any other, nested, needs a blank line first.
  renderMarkdown: (node, h, ctx) => {
    const written = (OrderedList.config.renderMarkdown as Render)(node, h, ctx)
    const nested = ctx.parentType === BULLET_ITEM || ctx.parentType === TASK_ITEM
    return nested && (node.attrs?.start ?? 1) !== 1 ? `\n${written}` : written
  },
})

/** A list's first marker with nothing but blanks after it. */
const BLANKS_AFTER_BARE_MARKER = /^( {0,3}[-*+])[ \t]+(?=\n)/

/** marked reads `- ` with nothing after it as text, not as an empty item, so what is nested under it falls out. */
const EmptyFirstItem = Extension.create({
  name: 'emptyFirstItem',
  markdownTokenizer: {
    name: 'emptyFirstItem',
    level: 'block',
    start: () => -1,
    tokenize: (src, _tokens, lexer) => {
      if (!BLANKS_AFTER_BARE_MARKER.test(src)) return undefined
      const trimmed = src.replace(BLANKS_AFTER_BARE_MARKER, '$1')
      const [list] = lexer.blockTokens(trimmed)
      if (list?.type !== 'list') return undefined
      return { ...list, raw: src.slice(0, list.raw!.length + src.length - trimmed.length) }
    },
  },
})

/** The closest list item around the caret. */
const innermostItem = ({ selection: { $from } }: EditorState) => {
  for (let depth = $from.depth; depth > 0; depth--) {
    const { name } = $from.node(depth).type
    if (name === BULLET_ITEM || name === TASK_ITEM) return name
  }
}

const TaskItemNode = TaskItem.extend({
  parseMarkdown: (token, helpers) => validItem((TaskItem.config.parseMarkdown as Parse)(token, helpers)),
  addKeyboardShortcuts() {
    const keys = this.parent?.() ?? {}
    // These keys run before a bullet's: from a bullet under a task they would move the task, not the bullet.
    const inTask = (key: string) => () => innermostItem(this.editor.state) === TASK_ITEM && keys[key]({ editor: this.editor })
    return { ...keys, Tab: inTask('Tab'), 'Shift-Tab': inTask('Shift-Tab') }
  },
})

/** Typing `[ ] ` at the start of a bullet turns that item into a checklist item. */
const ChecklistFromBullet = Extension.create({
  name: 'checklistFromBullet',
  addInputRules() {
    return [
      new InputRule({
        find: (before) => {
          const marker = checklistMarker(before)
          return marker && { index: 0, text: before, data: marker }
        },
        handler: ({ state, range, match, chain }) => {
          if (state.selection.$from.node(-1).type.name !== BULLET_ITEM) return null
          const { checked } = (match as unknown as { data: { checked: boolean } }).data
          chain().deleteRange(range).toggleTaskList().updateAttributes(TASK_ITEM, { checked }).run()
        },
      }),
    ]
  },
})

const CODE_BLOCK = 'codeBlock'

/** The language of a code block, as `data-language` on the block so the page can label it. No highlighting. */
const CodeLanguageLabel = Extension.create({
  name: 'codeLanguageLabel',
  addProseMirrorPlugins: () => [
    new Plugin({
      props: {
        decorations: ({ doc }) => {
          const marks: Decoration[] = []
          doc.descendants((node, pos) => {
            if (node.type.name === CODE_BLOCK && node.attrs.language) {
              marks.push(Decoration.node(pos, pos + node.nodeSize, { 'data-language': String(node.attrs.language) }))
            }
          })
          return DecorationSet.create(doc, marks)
        },
      },
    }),
  ],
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

/** What the app's Markdown subset can say, and nothing more: no strike or underline. */
export const descriptionExtensions = ({ knownIssue = () => true, placeholder = DESCRIPTION_PLACEHOLDER }: DescriptionOptions = {}) => [
  StarterKit.configure({
    heading: { levels: HEADING_LEVELS },
    strike: false,
    underline: false,
    // No empty paragraph kept after a list or a code block: it only adds blank space at the end.
    trailingNode: false,
    listItem: false,
    orderedList: false,
    link: { openOnClick: false, autolink: true, HTMLAttributes: { target: '_blank', rel: 'noreferrer noopener' } },
  }),
  Markdown,
  ListItemNode,
  OrderedListNode,
  EmptyFirstItem,
  TaskList,
  TaskItemNode.configure({ nested: true }),
  ChecklistFromBullet,
  MentionNode,
  issueMentionNode(knownIssue),
  IssueFileNode,
  FileUploadNode,
  TypedLinks,
  CodeLanguageLabel,
  Placeholder.configure({ placeholder }),
]
