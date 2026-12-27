import { Extension, type Editor } from '@tiptap/core'
import type { Node } from '@tiptap/pm/model'
import { Plugin, PluginKey, type EditorState } from '@tiptap/pm/state'
import { Decoration, DecorationSet } from '@tiptap/pm/view'

/** The words of a due date in the description: `set` it, or only `offer` one. */
export type DueMarkKind = 'set' | 'offer'
export type DueMark = { from: number; to: number; kind: DueMarkKind }

const CLASS = 'due-words'
const HINT: Record<DueMarkKind, string> = { set: 'Click: not a due date', offer: 'Click: set as due date' }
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

const key = new PluginKey<DueMark | null>('dueMark')

/** The kind of the marked words, when the caret is right after them. */
export function markBeforeCaret(state: EditorState): DueMarkKind | null {
  const mark = key.getState(state)
  return mark && state.selection.empty && state.selection.from === mark.to ? mark.kind : null
}

/** Draws the words of `showDueMark`, never in the text itself. `onWords` hears a click on them, and the key that does the same. */
export const dueMarks = (onWords: (kind: DueMarkKind) => void) =>
  Extension.create({
    name: 'dueMarks',
    priority: PRIORITY,
    addProseMirrorPlugins: () => [
      new Plugin<DueMark | null>({
        key,
        state: {
          init: () => null,
          apply: (tr, mark) => {
            const next = tr.getMeta(key) as DueMark | null | undefined
            if (next !== undefined) return next
            if (!mark || !tr.docChanged) return mark
            const moved = { from: tr.mapping.map(mark.from, 1), to: tr.mapping.map(mark.to, -1), kind: mark.kind }
            return moved.from < moved.to ? moved : null
          },
        },
        props: {
          decorations: (state) => {
            const mark = key.getState(state)
            return mark ? DecorationSet.create(state.doc, [Decoration.inline(mark.from, mark.to, { class: `${CLASS} ${mark.kind}`, title: HINT[mark.kind] })]) : null
          },
          handleKeyDown: (view, event) => {
            if (event.isComposing || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey) return false
            const kind = markBeforeCaret(view.state)
            if (!kind || event.key !== { offer: 'Tab', set: 'Backspace' }[kind]) return false
            onWords(kind)
            return true
          },
          handleClick: (view, _pos, event) => {
            const words = (event.target as Element).closest(`.${CLASS}`)
            const mark = key.getState(view.state)
            if (words && mark && !event.shiftKey && !event.metaKey && !event.ctrlKey) onWords(mark.kind)
            // The caret still goes where the click was.
            return false
          },
        },
      }),
    ],
  })

export const showDueMark = (editor: Editor, mark: DueMark | null) => editor.view.dispatch(editor.state.tr.setMeta(key, mark))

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
