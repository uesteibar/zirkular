import { useEditorState, type Editor } from '@tiptap/react'
import { useEffect, useRef, useState } from 'react'
import { dueTextOf, followDueText, markBeforeCaret, NO_DUE_TEXT, placeOf, showDueMarks, type DueMark, type DueText } from './dueMark'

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

/** Draws words read from that text, where they stand in it. Says which of them the caret is right after. */
export function useDueMarks(editor: Editor | null, text: DueText, marks: DueMark[]): DueMark | null {
  const drawn = JSON.stringify(marks)
  useEffect(() => {
    if (!editor || editor.isDestroyed) return
    showDueMarks(
      editor,
      (JSON.parse(drawn) as DueMark[]).map((mark) => ({ ...mark, ...placeOf(text, mark) })),
    )
  }, [editor, text, drawn])
  return useEditorState({ editor, selector: ({ editor: ed }) => (ed?.isFocused ? markBeforeCaret(ed.state) : null) })
}
