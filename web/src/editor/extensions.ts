import { Extension, InputRule, type Mark, markInputRule, markPasteRule, Node } from '@tiptap/core'
import { Code } from '@tiptap/extension-code'
import { CodeBlock } from '@tiptap/extension-code-block'
import { TaskItem, TaskList } from '@tiptap/extension-list'
import { Plugin, type EditorState } from '@tiptap/pm/state'
import { Decoration, DecorationSet } from '@tiptap/pm/view'
import { Placeholder } from '@tiptap/extensions'
import StarterKit from '@tiptap/starter-kit'
import { codeBlockView } from './codeBlockView'
import { DESCRIPTION_PLACEHOLDER } from './placeholder'
import { checklistMarker, typedLink, type TypedLink, writtenAsAddress } from './links'
import { FILE_NODE, FILE_UPLOAD_NODE, ISSUE_NODE, MENTION_NODE } from './nodeNames'
import { inCell, TableEditing } from './tableEditing'
import { tableNodes } from './tableNodes'

export { FILE_NODE, FILE_UPLOAD_NODE, ISSUE_NODE, MENTION_NODE }

const HEADING_LEVELS: (1 | 2 | 3 | 4)[] = [1, 2, 3, 4]

const ISSUE_KEY_THEN_SPACE = /(?<![\w-])([A-Z][A-Z0-9]{1,9}-\d+) $/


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

/** `![alt](url)` of one of the issue's files: an atom in the editor, the same text going back out. */
export const IssueFileNode = Node.create({
  name: FILE_NODE,
  group: 'inline',
  inline: true,
  atom: true,
  selectable: true,
  addAttributes: () => ({ src: { default: '' }, alt: { default: '' } }),
  parseHTML: () => [{ tag: 'span[data-file]' }],
  renderHTML: ({ node }) => ['span', { 'data-file': node.attrs.src }, node.attrs.alt],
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
})

const BULLET_ITEM = 'listItem'
const TASK_ITEM = 'taskItem'

/** The reader has code inside bold, italics and links, so code takes other marks with it. */
const CodeMark = Code.extend({ excludes: '' })

/** `open`: the stored fence has no closing line, and is written back without one. */
const CodeBlockNode = CodeBlock.extend({
  addAttributes() {
    return { ...this.parent?.(), open: { default: false, rendered: false } }
  },
  addNodeView: () => codeBlockView,
})

/** The closest list item around the caret. */
const innermostItem = ({ selection: { $from } }: EditorState) => {
  for (let depth = $from.depth; depth > 0; depth--) {
    const { name } = $from.node(depth).type
    if (name === BULLET_ITEM || name === TASK_ITEM) return name
  }
}

const TaskItemNode = TaskItem.extend({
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
              marks.push(Decoration.node(pos, pos + node.nodeSize, { 'data-language': String(node.attrs.language).split(/\s/)[0]! }))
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

const DIVIDER = 'horizontalRule'

/**
 * What typing or pasting makes bold or italic. A space inside the marks is arithmetic, `*args and **kwargs` or a list
 * of globs, and so are a dot or a slash at the edge (`*.ts,*.tsx`, `**\/dist/**`). Underscores need words with a space
 * between them: around one word they are a name, as in `__init__`.
 */
const EMPHASIS: Record<string, string[]> = {
  bold: [String.raw`\*\*((?!\s)[^*]*[^*\s/])\*\*`, String.raw`__((?!\s)[^_]+\s[^_]*[^_\s])__`],
  italic: [String.raw`\*((?![\s./])[^*]*[^*\s/])\*`, String.raw`_((?!\s)[^_]+\s[^_]*[^_\s])_`],
}

const withEmphasis = (mark: Mark, forms: string[]) =>
  mark.extend({
    addInputRules() {
      return forms.map((form) => markInputRule({ find: new RegExp(`(?:^|\\s)${form}$`), type: this.type }))
    },
    addPasteRules() {
      return forms.map((form) => markPasteRule({ find: new RegExp(`(?:^|\\s)${form}`, 'g'), type: this.type }))
    },
  })

/** Typing `---` puts the divider beside the paragraph it was typed in, which would part the table a cell is in. */
const withDividerOutOfCells = (divider: Node) => {
  const outOfCells = (rule: InputRule) =>
    new InputRule({ find: rule.find, undoable: rule.undoable, handler: (props) => (inCell(props.state.selection.$from) ? null : rule.handler(props)) })
  return divider.extend({
    addInputRules() {
      return (this.parent?.() ?? []).map(outOfCells)
    },
  })
}

const Blocks = StarterKit.extend({
  addExtensions() {
    return (this.parent?.() ?? []).map((x) => {
      if (x.name === DIVIDER) return withDividerOutOfCells(x as Node)
      const forms = EMPHASIS[x.name]
      return forms ? withEmphasis(x as Mark, forms) : x
    })
  },
})

/** What the app's Markdown subset can say, and nothing more: no strike or underline. */
export const descriptionExtensions = ({ knownIssue = () => true, placeholder = DESCRIPTION_PLACEHOLDER }: DescriptionOptions = {}) => [
  Blocks.configure({
    // The one of `tableNodes` holds tables too.
    document: false,
    heading: { levels: HEADING_LEVELS },
    strike: false,
    underline: false,
    // No empty paragraph kept after a list or a code block: it only adds blank space at the end.
    trailingNode: false,
    code: false,
    codeBlock: false,
    link: { openOnClick: false, autolink: true, shouldAutoLink: writtenAsAddress, HTMLAttributes: { target: '_blank', rel: 'noreferrer noopener' } },
  }),
  CodeMark,
  CodeBlockNode,
  TaskList,
  TaskItemNode.configure({ nested: true }),
  ChecklistFromBullet,
  MentionNode,
  issueMentionNode(knownIssue),
  IssueFileNode,
  FileUploadNode,
  ...tableNodes,
  TableEditing.configure({ knownIssue }),
  TypedLinks,
  CodeLanguageLabel,
  Placeholder.configure({ placeholder }),
]
