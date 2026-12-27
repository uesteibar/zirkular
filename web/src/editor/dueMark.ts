import { Extension, type Editor } from '@tiptap/core'
import type { Node } from '@tiptap/pm/model'
import { Plugin, PluginKey, type EditorState } from '@tiptap/pm/state'
import { Decoration, DecorationSet } from '@tiptap/pm/view'

/** Words of a due date or a repeat in the description: they `set` it, or only `offer` one. */
export type DueMarkKind = 'set' | 'offer'
export type DueMark = { from: number; to: number; kind: DueMarkKind; of: 'due' | 'repeat' }

const CLASS = 'due-words'
export const WORDS_HINT: Record<DueMark['of'], Record<DueMarkKind, string>> = {
  due: { set: 'Click: not a due date', offer: 'Click: set as due date' },
  repeat: { set: 'Click: not a repeat', offer: 'Click: set as repeat' },
}
/** Before the keys of lists and tables: right after the words, Tab is theirs. */
const PRIORITY = 1100
/** ProseMirror takes in the last of a composition a moment after it ends. */
const COMPOSED_MS = 50

/** Text of the description as one string, a line for each block, and where each line starts in it and in the document. */
export type DueText = { text: string; lines: { at: number; pos: number }[] }
export const NO_DUE_TEXT: DueText = { text: '', lines: [] }

/** Stands for what no date is read from: code, a link, a mention, a file. One for each place, so places stay the same. */
const OPAQUE = '\ufffc'
const NOT_READ = new Set(['codeBlock', 'blockquote'])
const NOT_READ_MARKS = new Set(['code', 'link'])

function pieceOf(node: Node): string {
  if (node.type.name === 'hardBreak') return '\n'
  const read = node.isText && !node.marks.some((m) => NOT_READ_MARKS.has(m.type.name))
  return read ? node.text! : OPAQUE.repeat(node.nodeSize)
}

export function dueTextOf(doc: Node): DueText {
  const lines: DueText['lines'] = []
  let text = ''
  doc.descendants((node, pos) => {
    if (NOT_READ.has(node.type.name)) return false
    if (!node.isTextblock) return true
    if (lines.length) text += '\n'
    lines.push({ at: text.length, pos: pos + 1 })
    node.forEach((child) => void (text += pieceOf(child)))
    return false
  })
  return { text, lines }
}

/** Where a piece of that text stands in the document. */
export function placeOf({ lines }: DueText, { from, to }: { from: number; to: number }): { from: number; to: number } {
  const line = lines.filter((l) => l.at <= from).at(-1)!
  return { from: line.pos + from - line.at, to: line.pos + to - line.at }
}

const key = new PluginKey<DueMark[]>('dueMark')

/** The marked words the caret is right after. */
export function markBeforeCaret(state: EditorState): DueMark | null {
  const { empty, from } = state.selection
  return (empty && key.getState(state)?.find((mark) => mark.to === from)) || null
}

/** Draws the words of `showDueMarks`, never in the text itself. `onWords` hears a click on them, and the key that does the same. */
export const dueMarks = (onWords: (mark: DueMark) => void) =>
  Extension.create({
    name: 'dueMarks',
    priority: PRIORITY,
    addProseMirrorPlugins: () => [
      new Plugin<DueMark[]>({
        key,
        state: {
          init: () => [],
          apply: (tr, marks) => {
            const next = tr.getMeta(key) as DueMark[] | undefined
            if (next) return next
            if (!tr.docChanged) return marks
            return marks.map((m) => ({ ...m, from: tr.mapping.map(m.from, 1), to: tr.mapping.map(m.to, -1) })).filter((m) => m.from < m.to)
          },
        },
        props: {
          decorations: (state) =>
            DecorationSet.create(
              state.doc,
              key.getState(state)!.map(({ from, to, kind, of }) => Decoration.inline(from, to, { class: `${CLASS} ${kind}`, title: WORDS_HINT[of][kind], 'data-words': of })),
            ),
          handleKeyDown: (view, event) => {
            if (event.isComposing || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey) return false
            const mark = markBeforeCaret(view.state)
            if (!mark || event.key !== { offer: 'Tab', set: 'Backspace' }[mark.kind]) return false
            onWords(mark)
            return true
          },
          handleClick: (view, _pos, event) => {
            const of = (event.target as Element).closest<HTMLElement>(`.${CLASS}`)?.dataset.words
            const mark = key.getState(view.state)!.find((m) => m.of === of)
            if (mark && !event.shiftKey && !event.metaKey && !event.ctrlKey) onWords(mark)
            // The caret still goes where the click was.
            return false
          },
        },
      }),
    ],
  })

export const showDueMarks = (editor: Editor, marks: DueMark[]) => editor.view.dispatch(editor.state.tr.setMeta(key, marks))

/** Calls `onText` after each change of the document, but never inside a word an IME is still composing. */
export function followDueText(editor: Editor, onText: (text: DueText) => void): () => void {
  let read = editor.state.doc
  let timer: ReturnType<typeof setTimeout> | undefined
  const look = () => {
    if (editor.isDestroyed || editor.view.composing || editor.state.doc.eq(read)) return
    read = editor.state.doc
    onText(dueTextOf(read))
  }
  const composed = () => void (timer = setTimeout(look, COMPOSED_MS))
  const { dom } = editor.view
  editor.on('transaction', look)
  dom.addEventListener('compositionend', composed)
  return () => {
    clearTimeout(timer)
    editor.off('transaction', look)
    dom.removeEventListener('compositionend', composed)
  }
}
