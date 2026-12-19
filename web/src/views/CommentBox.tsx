import { EditorContent } from '@tiptap/react'
import { useEffect, useRef, useState } from 'react'
import { altOf } from '../editor/fileUploads'
import { COMMENT_PLACEHOLDER } from '../editor/placeholder'
import { markdownOf, useRichEditor } from '../editor/useRichEditor'
import { addComment } from '../replica/actions'
import { cancelUpload, discardHeld, releaseFiles, uploadFile, useUploads } from '../replica/fileActions'
import { fileHref, formatSize } from '../replica/files'
import type { IssueFile } from '../replica/types'
import { Icon } from '../ui/icons'
import { pickFiles } from '../ui/pickFiles'
import { SendButton } from './composerParts'
import { useReply } from './replyTarget'

/** A file uploaded for this comment, and whether the text shows it (a picture pasted in) or a chip does. */
type Held = { file: IssueFile; inline: boolean }

/** The comment box: the same editor as the description, in a rounded box that grows as you type. */
export default function CommentBox({ issueKey }: { issueKey: string }) {
  const [empty, setEmpty] = useState(true)
  const [held, setHeld] = useState<Held[]>([])
  const heldNow = useRef(held)
  heldNow.current = held
  const reply = useReply((s) => (s.target?.issueKey === issueKey ? s.target : null))
  const going = useUploads((s) => s.items).filter((u) => u.issue_key === issueKey && u.held)

  // Files never sent with a comment are not kept: leaving the page, or the box, takes them back.
  useEffect(() => () => discardHeld(heldNow.current.map((h) => h.file.id)), [])

  const keep = async (file: File, inline: boolean) => {
    const uploaded = await uploadFile(issueKey, file, { hold: true })
    if (uploaded) setHeld((h) => [...h, { file: uploaded, inline }])
    return uploaded
  }
  const editor = useRichEditor({
    content: '',
    label: 'Comment',
    placeholder: COMMENT_PLACEHOLDER,
    onChange: (md) => setEmpty(!md && !chips(heldNow.current).length),
    onSubmit: () => send(),
    uploader: keep,
  })
  const chips = (all: Held[]) => all.filter((h) => !h.inline)
  const shown = chips(held)
  const box = useRef<HTMLDivElement>(null)

  // Choosing a comment to answer brings the box into view with the caret in it.
  useEffect(() => {
    if (!reply || !editor) return
    editor.commands.focus('end')
    box.current?.closest('.composer-box')?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
  }, [reply?.id, editor]) // eslint-disable-line react-hooks/exhaustive-deps

  const send = () => {
    if (!editor || going.length) return
    const body = markdownOf(editor)
    if (!body && !shown.length) return
    // A picture still in the text goes with the comment; one taken out of the text is not wanted any more.
    const kept = held.filter((h) => !h.inline || body.includes(fileHref(h.file)))
    const dropped = held.filter((h) => !kept.includes(h))
    editor.commands.clearContent(true)
    setEmpty(true)
    setHeld([])
    void addComment(issueKey, body, kept.map((h) => h.file.id), reply ? { id: reply.id, author: reply.author } : undefined)
    useReply.getState().cancel()
    releaseFiles(kept.map((h) => h.file.id))
    discardHeld(dropped.map((h) => h.file.id))
  }
  const choose = async () => {
    const files = await pickFiles()
    // A picture chosen with the button is a chip, like any file: only a paste or a drop puts it in the text.
    await Promise.all(files.map((f) => keep(f, false)))
  }
  const take = (id: string) => {
    discardHeld([id])
    setHeld((h) => h.filter((x) => x.file.id !== id))
  }

  return (
    <div className="composer-main" ref={box}>
      {(shown.length > 0 || going.length > 0) && (
        <ul className="composer-files" aria-label="Files for this comment">
          {shown.map(({ file }) => (
            <li className="composer-chip" key={file.id}>
              <Icon name="file-text" size="sm" />
              <span className="name" title={altOf(file.name)}>
                {file.name}
              </span>
              <span className="size num">{formatSize(file.size)}</span>
              <button type="button" onClick={() => take(file.id)} aria-label={`Remove ${file.name}`} title="Remove">
                <Icon name="x" size="sm" />
              </button>
            </li>
          ))}
          {going.map((u) => (
            <li className="composer-chip going" key={u.id}>
              <Icon name="file-text" size="sm" />
              <span className="name">{u.name}</span>
              <span className="size num">{Math.round(u.fraction * 100)}%</span>
              <button type="button" onClick={() => cancelUpload(u.id)} aria-label={`Cancel ${u.name}`} title="Cancel">
                <Icon name="x" size="sm" />
              </button>
              <span className="att-bar" role="progressbar" aria-valuenow={Math.round(u.fraction * 100)} aria-valuemin={0} aria-valuemax={100}>
                <span style={{ width: `${u.fraction * 100}%` }} />
              </span>
            </li>
          ))}
        </ul>
      )}
      <div className="composer-row">
        <button type="button" className="attach" onClick={() => void choose()} aria-label="Attach file" data-tip="Attach file">
          <Icon name="paperclip" />
        </button>
        <EditorContent editor={editor} className="ed-comment composer-text" />
        <SendButton disabled={(empty && !shown.length) || going.length > 0} onSend={send} />
      </div>
    </div>
  )
}
