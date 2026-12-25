import { EditorContent } from '@tiptap/react'
import { useEffect, useRef, useState } from 'react'
import { altOf } from '../editor/fileUploads'
import { COMMENT_PLACEHOLDER } from '../editor/placeholder'
import { markdownOf, prependMarkdown, setMarkdown, useRichEditor } from '../editor/useRichEditor'
import { cancelUpload, discardHeld, holdFile, releaseFiles, uploadFile, useUploads } from '../replica/fileActions'
import { fileHref, formatSize } from '../replica/files'
import { Icon } from '../ui/icons'
import { pickFiles } from '../ui/pickFiles'
import { SendButton } from './composerParts'
import { useReply } from './replyTarget'
import { boxShown, keepUnsent, sendComment, sentBy, takeUnsent, unsentKey, useUnsent, type Held } from './unsent'

/** The comment box: the same editor as the description, in a rounded box that grows as you type. */
export default function CommentBox({ issueKey }: { issueKey: string }) {
  const [empty, setEmpty] = useState(true)
  const [held, setHeld] = useState<Held[]>([])
  const heldNow = useRef(held)
  heldNow.current = held
  const reply = useReply((s) => (s.target?.issueKey === issueKey ? s.target : null))
  const going = useUploads((s) => s.items).filter((u) => u.issue_key === issueKey && u.held)

  const [draftKey] = useState(() => unsentKey(issueKey))
  const unsent = useUnsent((s) => !!s[draftKey])
  /** The box holds a comment that did not go: it stays in memory until it does, or until it is emptied. */
  const restored = useRef(false)
  const [stillMine] = useState(sentBy)
  const bodyNow = useRef('')
  const replyNow = useRef(reply)
  replyNow.current = reply
  /** A reply put back with a failed comment must not take the caret from where the reader is. */
  const quietReply = useRef<string | null>(null)

  // Files never sent with a comment are not kept: leaving the page, or the box, takes them back.
  useEffect(
    () => () => {
      const files = heldNow.current
      if (restored.current && stillMine() && (bodyNow.current || chips(files).length)) keepUnsent(draftKey, { body: bodyNow.current, files, reply: replyNow.current })
      else discardHeld(files.map((h) => h.file.id))
    },
    [], // eslint-disable-line react-hooks/exhaustive-deps
  )

  const keep = async (file: File, inline: boolean) => {
    const uploaded = await uploadFile(issueKey, file, { hold: true })
    if (uploaded) setHeld((h) => [...h, { file: uploaded, inline }])
    return uploaded
  }
  const editor = useRichEditor({
    content: '',
    label: 'Comment',
    placeholder: COMMENT_PLACEHOLDER,
    onChange: (md) => {
      bodyNow.current = md
      setEmpty(!md && !chips(heldNow.current).length)
    },
    onSubmit: () => send(),
    uploader: keep,
  })
  const chips = (all: Held[]) => all.filter((h) => !h.inline)
  const shown = chips(held)
  const box = useRef<HTMLDivElement>(null)

  // Choosing a comment to answer brings the box into view with the caret in it.
  useEffect(() => {
    if (!reply || !editor || quietReply.current === reply.id) return
    editor.commands.focus('end')
    box.current?.closest('.composer-box')?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
  }, [reply?.id, editor]) // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => boxShown(draftKey), [draftKey])
  // A comment that did not go comes back into the box, before anything typed since.
  useEffect(() => {
    const back = editor && unsent ? takeUnsent(draftKey) : undefined
    if (!editor || !back) return
    restored.current = true
    if (!markdownOf(editor)) setMarkdown(editor, back.body)
    else if (back.body) prependMarkdown(editor, back.body)
    bodyNow.current = markdownOf(editor)
    for (const h of back.files) holdFile(h.file.id)
    heldNow.current = [...back.files, ...heldNow.current]
    setHeld(heldNow.current)
    setEmpty(!bodyNow.current && !chips(heldNow.current).length)
    if (back.reply && !replyNow.current) {
      quietReply.current = back.reply.id
      useReply.getState().reply(back.reply)
    }
  }, [editor, unsent, draftKey]) // eslint-disable-line react-hooks/exhaustive-deps

  const send = () => {
    if (!editor || going.length) return
    const body = markdownOf(editor)
    if (!body && !shown.length) return
    // A picture still in the text goes with the comment; one taken out of the text is not wanted any more.
    const kept = held.filter((h) => !h.inline || body.includes(fileHref(h.file)))
    const dropped = held.filter((h) => !kept.includes(h))
    restored.current = false
    quietReply.current = null
    editor.commands.clearContent(true)
    bodyNow.current = ''
    setEmpty(true)
    heldNow.current = []
    setHeld([])
    sendComment(issueKey, { body, files: kept, reply })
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
