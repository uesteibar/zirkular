import { useEditorState, type Editor } from '@tiptap/react'
import { useEffect, useRef, useState } from 'react'
import { dueTextOf, followDueText, markBeforeCaret, NO_DUE_TEXT, placeOf, showDueMark, type DueMarkKind, type DueText } from './dueMark'

/** The description as text a due date can be read from. `onEdit` hears each change of it. */
export function useDueText(editor: Editor | null, onEdit: (before: string, after: string) => void): DueText {
  const [read, setRead] = useState(() => (editor ? dueTextOf(editor.state.doc) : NO_DUE_TEXT))
  const edit = useRef(onEdit)
  edit.current = onEdit
  useEffect(() => {
    if (!editor) return
    let last = dueTextOf(editor.state.doc)
    setRead(last)
    return followDueText(editor, (next) => {
      if (next.text !== last.text) edit.current(last.text, next.text)
      last = next
      setRead(next)
    })
  }, [editor])
  return read
}

/** Draws the words of a date read from that text. Says of which kind they are while the caret is right after them. */
export function useDueMark(editor: Editor | null, text: DueText, words: { from: number; to: number } | null, kind: DueMarkKind): DueMarkKind | null {
  const { from, to } = words ?? {}
  useEffect(() => {
    if (!editor || editor.isDestroyed) return
    showDueMark(editor, from === undefined || to === undefined ? null : { ...placeOf(text, { from, to }), kind })
  }, [editor, text, from, to, kind])
  return useEditorState({ editor, selector: ({ editor: ed }) => (ed?.isFocused ? markBeforeCaret(ed.state) : null) })
}
