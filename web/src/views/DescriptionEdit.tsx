import { EditorContent, type Editor } from '@tiptap/react'
import { useCallback, useEffect, useRef } from 'react'
import { stopEditing, useEditing, type CaretAt } from '../editor/editing'
import { TableTools } from '../editor/TableTools'
import { markdownOf, setMarkdown, useRichEditor } from '../editor/useRichEditor'
import type { FileUploader } from '../editor/fileUploads'
import type { TextField } from '../editor/textField'
import { issueWrite, recurrenceWrite, useTextField } from '../editor/useTextField'
import { uploadFile } from '../replica/fileActions'
import { useReplica } from '../replica/store'
import type { Issue, Recurrence } from '../replica/types'
import { Clash } from './Clash'

const focusAt = (editor: Editor, at: CaretAt) => editor.chain().focus(at, { scrollIntoView: false }).run()

// ───────────────────────────── the editor ─────────────────────────────

export default function DescriptionEdit({ issue }: { issue: Issue }) {
  const history = useReplica((s) => s.view.history[issue.key])
  const field = useTextField({ id: issue.key, field: 'description', stored: issue.description, write: issueWrite(issue.key, 'description'), history })
  return <DescriptionField key={issue.key} field={field} uploader={(file) => uploadFile(issue.key, file)} />
}

/** A recurring issue's description: it is the description of every copy it makes. Files have nowhere to go, so pasted files are ignored. */
export function RecurrenceDescriptionEdit({ rec }: { rec: Recurrence }) {
  const field = useTextField({
    id: rec.id,
    field: 'description',
    stored: rec.template.description,
    write: recurrenceWrite(rec.id, 'description'),
  })
  return <DescriptionField key={rec.id} field={field} />
}

function DescriptionField({ field, uploader }: { field: TextField; uploader?: FileUploader }) {
  const editorRef = useRef<Editor | null>(null)

  /** Puts the field's text in the editor when it holds another one. */
  const show = useCallback(() => {
    const ed = editorRef.current
    const text = field.shown()
    if (ed && !field.typing() && markdownOf(ed).trim() !== text.trim()) setMarkdown(ed, text)
  }, [field])

  const editor = useRichEditor({
    content: field.shown(),
    label: 'Description',
    uploader,
    followLinks: true,
    onFocus: () => {
      field.focus()
      // Before any key: a letter must go on top of what the server has, not of what was left on screen. Not now,
      // though: the click that focused the editor still holds positions in the text on screen.
      queueMicrotask(show)
    },
    onChange: (md) => field.type(md, md),
    onBlur: () => field.blur(),
  })
  editorRef.current = editor

  const text = field.shown()
  useEffect(show, [show, text, editor])

  const focus = useEditing((s) => s.field === 'description')
  const at = useEditing((s) => s.at)
  useEffect(() => {
    if (!focus || !editor) return
    stopEditing()
    focusAt(editor, at)
  }, [focus, at, editor])

  return (
    <>
      <EditorContent editor={editor} className="desc ed-desc" />
      <TableTools editor={editor} />
      <Clash field={field} />
    </>
  )
}
