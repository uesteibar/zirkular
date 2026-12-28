import { EditorContent } from '@tiptap/react'
import { useEffect, useRef, useState, type FocusEvent } from 'react'
import { TableTools } from '../editor/TableTools'
import { useRichEditor } from '../editor/useRichEditor'
import { describeEpic } from '../replica/actions'
import { useReplica } from '../replica/store'
import type { Epic } from '../replica/types'
import { menuSig } from '../ui/menu'
import { showToast } from '../ui/toast'
import { writtenMarkdown } from '../views/decision/answerField'
import { epicDescriptionDraft } from '../views/unsent'
import { descriptionRefusal, onEscape, stopEditingEpic } from './epics'

const LABEL = 'Description'
const PLACEHOLDER = 'Add a description…'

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

/**
 * The description of an epic in the editor, where the description was. Leaving or ⌘↵ saves, Escape puts it back. A text
 * the server would refuse is not sent: the editor stays open with it, and it is kept as a draft, as a comment that did
 * not go is.
 */
export function EpicDescribe({ epic }: { epic: Epic }) {
  const [draft] = useState(() => epicDescriptionDraft(epic.id))
  const [opened] = useState(epic.description)
  const [content] = useState(() => draft.read()?.body ?? opened)
  const written = useRef(content)
  const settled = useRef(false)
  const box = useRef<HTMLDivElement>(null)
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
  // The page can go with the caret still in the text, and then no blur comes. Strict mode also runs this with the editor
  // in place, and an epic that is gone has nothing to save.
  useEffect(() => {
    const at = box.current!
    return () => {
      if (!at.isConnected && useReplica.getState().view.epics[epic.id]) save()
    }
    // What `save` reads does not change while the editor is open.
  }, [])
  // A press on the `/` menu takes the focus nowhere, and only until the pick.
  const onBlur = (e: FocusEvent) => {
    if (e.relatedTarget || !menuSig()) save()
  }
  return (
    <div ref={box} onKeyDown={onEscape(close)} onBlur={onBlur}>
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
