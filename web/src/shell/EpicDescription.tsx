import { EditorContent } from '@tiptap/react'
import { useEffect, useRef, useState, type FocusEvent, type KeyboardEvent, type MouseEvent } from 'react'
import { TableTools } from '../editor/TableTools'
import { useRichEditor } from '../editor/useRichEditor'
import { describeEpic } from '../replica/actions'
import type { Epic } from '../replica/types'
import { menuSig } from '../ui/menu'
import { Rich } from '../ui/rich'
import { showToast } from '../ui/toast'
import { writtenMarkdown } from '../views/decision/answerField'
import { epicDescriptionDraft } from '../views/unsent'
import { descriptionRefusal, editEpicField, stopEditingEpic, useEpicUi } from './epics'

const LABEL = 'Description'
const PLACEHOLDER = 'Add a description…'
/** What answers a click in the text by itself. */
const CONTROL = 'a, button, input'

/** An epic's description written in the app's editor: Markdown in, Markdown out, with no `@` menu and no files. */
export function EpicDescriptionEditor({
  content,
  placeholder,
  className,
  autoFocus,
  onChange,
  onSubmit,
}: {
  content: string
  placeholder: string
  className: string
  autoFocus?: boolean
  onChange: (markdown: string) => void
  /** ⌘↵ or Ctrl+↵. */
  onSubmit: () => void
}) {
  const editor = useRichEditor({ content, label: LABEL, placeholder, mentions: false, onSubmit, onChange: (_, ed) => onChange(writtenMarkdown(ed)) })
  useEffect(() => {
    if (autoFocus) editor?.commands.focus('end', { scrollIntoView: false })
  }, [editor, autoFocus])
  return (
    <>
      <EditorContent editor={editor} className={className + ' ed-comment'} />
      <TableTools editor={editor} />
    </>
  )
}

/** The description on the epic's page: formatted text that becomes the editor in place. */
export function EpicDescription({ epic }: { epic: Epic }) {
  const editing = useEpicUi((s) => s.editing?.id === epic.id && s.editing.field === 'description')
  const edit = () => editEpicField(epic.id, 'description')
  if (editing) return <DescriptionEdit key={epic.id} epic={epic} />
  if (!epic.description)
    return (
      <span className="epic-desc ep-view empty" role="button" tabIndex={0} aria-label="Edit description" onClick={edit} onKeyDown={(e) => onEnter(e, edit)}>
        {PLACEHOLDER}
      </span>
    )
  const onClick = (e: MouseEvent) => {
    if (!(e.target as Element).closest(CONTROL)) edit()
  }
  // A group, not a button: the links in it stay links for a screen reader.
  return (
    <div className="epic-desc ep-view" role="group" tabIndex={0} aria-label="Edit description" onClick={onClick} onKeyDown={(e) => onEnter(e, edit)}>
      <Rich text={epic.description} />
    </div>
  )
}

/** Enter opens the editor and is not also typed in it. On a link in the text, it is the link's. */
function onEnter(e: KeyboardEvent, edit: () => void) {
  if (e.key !== 'Enter' || e.target !== e.currentTarget) return
  e.preventDefault()
  edit()
}

/**
 * Leaving or ⌘↵ saves, Escape puts it back. A text the server would refuse is not sent: the editor stays open with it, and
 * it is kept as a draft, as a comment that did not go is.
 */
function DescriptionEdit({ epic }: { epic: Epic }) {
  const [draft] = useState(() => epicDescriptionDraft(epic.id))
  const [opened] = useState(epic.description)
  const [content] = useState(() => draft.read()?.body ?? opened)
  const written = useRef(content)
  const settled = useRef(false)
  const close = () => {
    settled.current = true
    draft.write({ body: '' })
    stopEditingEpic()
  }
  const save = () => {
    if (settled.current) return
    const refusal = descriptionRefusal(written.current)
    if (refusal) {
      draft.write({ body: written.current })
      showToast(refusal, 'x')
      return
    }
    close()
    if (written.current !== opened) void describeEpic(epic.id, written.current)
  }
  // A press on the `/` menu takes the focus nowhere, and only until the pick.
  const onBlur = (e: FocusEvent) => {
    if (e.relatedTarget || !menuSig()) save()
  }
  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key !== 'Escape') return
    e.preventDefault()
    e.stopPropagation()
    close()
  }
  return (
    <div onKeyDown={onKeyDown} onBlur={onBlur}>
      <EpicDescriptionEditor
        content={content}
        placeholder={PLACEHOLDER}
        className="epic-desc ep-edit"
        autoFocus
        onChange={(to) => void (written.current = to)}
        onSubmit={save}
      />
    </div>
  )
}
