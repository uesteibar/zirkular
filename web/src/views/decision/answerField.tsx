import { EditorContent, type Editor } from '@tiptap/react'
import { useEffect, useLayoutEffect, useRef, type RefObject } from 'react'
import { FILE_UPLOAD_NODE } from '../../editor/extensions'
import { uploadInto, type FileUploader } from '../../editor/fileUploads'
import { TableTools } from '../../editor/TableTools'
import { appendMarkdown, sentMarkdown, setMarkdown, useRichEditor } from '../../editor/useRichEditor'
import { mediaKind } from '../../replica/files'
import type { IssueFile } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { pickFiles } from '../../ui/pickFiles'
import { PICTURE_TYPES } from './pictures'

/** What W puts the caret in. */
export type Focusable = { focus: () => void }

/** The pictures of one field. `append` puts one at the end of its text, for when the editor it was put into is gone. */
export type FieldPictures = { upload: FileUploader; append: (file: IssueFile) => void }

/** What is in the document and says nothing: a line break, and the place of a picture that is not up yet. */
const SILENT = new Set(['hardBreak', FILE_UPLOAD_NODE])
/** What stands between two blocks of Markdown. */
export const BLOCK_GAP = '\n\n'

/** The Markdown of what is written, or nothing: an emptied list would otherwise go as its bare marker. */
export function writtenMarkdown(editor: Editor): string {
  let words = false
  editor.state.doc.descendants((node) => {
    if (words) return false
    if (node.isText ? node.text?.trim() : node.isInline && node.isLeaf && !SILENT.has(node.type.name)) words = true
  })
  return words ? sentMarkdown(editor) : ''
}

/** The comment box's paperclip. The field can go while the person chooses: `upload` then finds the text it was for. */
function AttachPicture({ editor, upload }: { editor: Editor; upload: FileUploader }) {
  const choose = async () => {
    const files = await pickFiles(PICTURE_TYPES)
    if (!editor.isDestroyed) return uploadInto(editor, files, upload)
    for (const file of files) void upload(file, !!mediaKind(file))
  }
  return (
    <button type="button" className="attach" onClick={() => void choose()} aria-label="Attach picture" data-tip="Attach picture">
      <Icon name="paperclip" />
    </button>
  )
}

/**
 * An answer written in the app's editor, inside the box of a field: Markdown in, Markdown out, with pictures and no `@`
 * menu. The request's keys send it, so ⌘↵ here does nothing of its own. A `value` from elsewhere (Undo, an answer
 * that did not go) replaces what the editor shows.
 */
export function AnswerField({
  value,
  onChange,
  label,
  placeholder,
  big,
  focusRef,
  pictures,
}: {
  value: string
  onChange: (markdown: string) => void
  label: string
  placeholder: string
  big?: boolean
  focusRef?: RefObject<Focusable | null>
  pictures: FieldPictures
}) {
  const shown = useRef(value)
  /** How often the text was replaced from elsewhere: a picture on its way lost its place in it then. */
  const replaced = useRef(0)
  const upload: FileUploader = async (file, inline) => {
    const [into, then] = [editor, replaced.current]
    const uploaded = await pictures.upload(file, inline)
    if (!uploaded || (!into.isDestroyed && then === replaced.current)) return uploaded
    pictures.append(uploaded)
    return null
  }
  const editor = useRichEditor({
    content: value,
    label,
    placeholder,
    mentions: false,
    uploader: upload,
    onSubmit: () => {},
    onChange: (_, ed) => {
      shown.current = writtenMarkdown(ed)
      onChange(shown.current)
    },
  })
  useEffect(() => {
    if (!editor || editor.isDestroyed || value === shown.current) return
    const start = shown.current + BLOCK_GAP
    shown.current = value
    // A picture that arrived late: the caret stays where the person is writing.
    if (start !== BLOCK_GAP && value.startsWith(start)) return void appendMarkdown(editor, value.slice(start.length))
    replaced.current++
    setMarkdown(editor, value, { undoable: false })
  }, [editor, value])
  // On every render: two fields share the ref while the viewer is open, and the one that stays takes it back.
  useLayoutEffect(() => {
    if (!focusRef) return
    focusRef.current = editor ? { focus: () => editor.commands.focus('end') } : null
    return () => void (focusRef.current = null)
  })
  return (
    <>
      <div className={'rq-field ed-answer' + (big ? ' big' : '')}>
        <EditorContent editor={editor} className="ed-comment" />
        <AttachPicture editor={editor} upload={upload} />
      </div>
      <TableTools editor={editor} />
    </>
  )
}
