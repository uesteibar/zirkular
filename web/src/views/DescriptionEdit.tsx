import { EditorContent, type Editor } from '@tiptap/react'
import { useCallback, useEffect, useRef, useState } from 'react'
import { stopEditing, useEditing, type CaretAt } from '../editor/editing'
import { markdownOf, setMarkdown, useRichEditor } from '../editor/useRichEditor'
import type { FileUploader } from '../editor/fileUploads'
import { useAutosave, type Write } from '../editor/useTextAutosave'
import { saveText } from '../replica/actions'
import { uploadFile } from '../replica/fileActions'
import { saveRecurrenceText } from '../replica/recurrenceActions'
import { useReplica } from '../replica/store'
import type { Issue, LogEvent, Recurrence } from '../replica/types'
import { useSession } from '../session'
import { useMember } from '../ui/people'
import { Rich } from '../ui/rich'

const focusAt = (editor: Editor, at: CaretAt) => editor.chain().focus(at, { scrollIntoView: false }).run()

/** The last description edit by anyone else, newest first. */
const lastOtherEditor = (history: LogEvent[] | undefined, me: string) =>
  [...(history ?? [])].reverse().find((e) => e.actor !== me && (e.payload as { description?: unknown }).description)?.actor

type Theirs = { text: string; by: string | undefined }

// ───────────────────────────── the editor ─────────────────────────────

export default function DescriptionEdit({ issue }: { issue: Issue }) {
  const history = useReplica((s) => s.view.history[issue.key])
  return (
    <DescriptionField
      id={issue.key}
      text={issue.description}
      write={(to, opts) => saveText(issue.key, 'description', to, opts)}
      uploader={(file) => uploadFile(issue.key, file)}
      history={history}
    />
  )
}

/** A recurring issue's description: it is the description of every copy it makes. Files have nowhere to go, so pasted files are ignored. */
export function RecurrenceDescriptionEdit({ rec }: { rec: Recurrence }) {
  return <DescriptionField id={rec.id} text={rec.template.description} write={(to, opts) => saveRecurrenceText(rec.id, 'description', to, opts)} />
}

type FieldProps = {
  /** Names what is edited: a new one starts a new autosave. */
  id: string
  /** The text the replica holds. */
  text: string
  write: Write
  uploader?: FileUploader
  /** The edits behind `text`, to name who else changed it. */
  history?: LogEvent[]
}

function DescriptionField({ id, text, write, uploader, history }: FieldProps) {
  const me = useSession((s) => s.member!.id)
  const stored = useRef(text)
  stored.current = text
  const focused = useRef(false)
  // True once something was typed since the editor got focus: then a change by someone else is a clash.
  const typed = useRef(false)
  // Every text this editor has put in the replica. The replica showing one of them back is not someone else's edit.
  const mine = useRef(new Set([text]))
  // After a failed save the replica goes back to the old text, but what is on screen is what was typed.
  const failed = useRef(false)
  const [theirs, setTheirs] = useState<Theirs | null>(null)
  const [viewing, setViewing] = useState(false)
  const [done, setDone] = useState(false)
  const editorRef = useRef<Editor | null>(null)
  const save = useAutosave(id + '|description', write, (f) => (failed.current = f))

  const editor = useRichEditor({
    content: text,
    label: 'Description',
    uploader,
    followLinks: true,
    onFocus: () => {
      focused.current = true
      typed.current = false
      mine.current = new Set([stored.current])
      setTheirs(null)
      setViewing(false)
      setDone(false)
    },
    onChange: (md) => {
      typed.current = true
      // The server trims what it stores, so the text comes back either way.
      mine.current.add(md).add(md.trim())
      save.change(md)
    },
    onBlur: () => {
      focused.current = false
      setDone(true)
      void save.flush()
    },
  })
  editorRef.current = editor

  // The replica moves: someone else wrote, or our own write came back.
  useEffect(() => {
    const ed = editorRef.current
    if (!ed) return
    const description = text
    if (mine.current.has(description) || failed.current) return
    if (focused.current) {
      // Not while the person types: the editor keeps their text. If they typed, tell them on blur.
      if (typed.current) setTheirs({ text: description, by: lastOtherEditor(history, me) })
      else setMarkdown(ed, description)
      return
    }
    if (markdownOf(ed).trim() !== description.trim()) setMarkdown(ed, description)
  }, [text, history, me])

  const focus = useEditing((s) => s.field === 'description')
  const at = useEditing((s) => s.at)
  useEffect(() => {
    if (!focus || !editor) return
    stopEditing()
    focusAt(editor, at)
  }, [focus, at, editor])

  const takeTheirs = useCallback(() => {
    if (!theirs || !editor) return
    setMarkdown(editor, theirs.text)
    mine.current.add(theirs.text)
    void write(theirs.text, { keepalive: false }).catch(() => (failed.current = true))
    setTheirs(null)
    setViewing(false)
  }, [theirs, editor, write])

  return (
    <>
      <EditorContent editor={editor} className="desc ed-desc" />
      {theirs && done && <Clash theirs={theirs} viewing={viewing} onView={() => setViewing((v) => !v)} onUse={takeTheirs} />}
    </>
  )
}

function Clash({ theirs, viewing, onView, onUse }: { theirs: Theirs; viewing: boolean; onView: () => void; onUse: () => void }) {
  const who = useMember(theirs.by)
  return (
    <div className="ed-clash" role="status">
      <span>
        {who ? who.short : 'Someone'} also edited this.{' '}
        <button type="button" className="linkish" onClick={onView} aria-expanded={viewing}>
          {viewing ? 'Hide their version' : 'View their version'}
        </button>
      </span>
      {viewing && (
        <div className="ed-theirs">
          <div className="desc">{theirs.text ? <Rich text={theirs.text} /> : <p className="no-desc">Empty</p>}</div>
          <button type="button" className="linkish" onClick={onUse}>
            Use theirs
          </button>
        </div>
      )}
    </div>
  )
}
