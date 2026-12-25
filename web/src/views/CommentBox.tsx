import { EditorContent } from '@tiptap/react'
import { useEffect, useRef, useState } from 'react'
import { altOf, takeOutFiles } from '../editor/fileUploads'
import { COMMENT_PLACEHOLDER } from '../editor/placeholder'
import { markdownOf, prependMarkdown, setMarkdown, useRichEditor } from '../editor/useRichEditor'
import { cancelUpload, discardHeld, holdFile, releaseFiles, uploadFile, useUploads } from '../replica/fileActions'
import { fileHref, formatSize } from '../replica/files'
import { Icon } from '../ui/icons'
import { pickFiles } from '../ui/pickFiles'
import { SendButton } from './composerParts'
import { GoneFiles } from './GoneFiles'
import { useReply, type ReplyTarget } from './replyTarget'
import { commentDraft, goneAmong, sendComment, showsDrafts, together, type CommentDraft, type Held } from './unsent'

/** The comment box: the same editor as the description, in a rounded box that grows as you type. */
export default function CommentBox({ issueKey }: { issueKey: string }) {
  const [empty, setEmpty] = useState(true)
  const [held, setHeld] = useState<Held[]>([])
  const heldNow = useRef(held)
  heldNow.current = held
  const reply = useReply((s) => (s.target?.issueKey === issueKey ? s.target : null))
  const going = useUploads((s) => s.items).filter((u) => u.issue_key === issueKey && u.held)

  // What the box holds is kept as it changes: a reload runs nothing on its way out.
  const [draft] = useState(() => commentDraft(issueKey))
  const [gone, setGone] = useState<string[]>([])
  const bodyNow = useRef('')
  const replyNow = useRef(reply)
  replyNow.current = reply
  /** A reply put back with its draft must not take the caret from where the reader is. */
  const quietReply = useRef<string | null>(null)
  const write = () => draft.write({ body: bodyNow.current, files: heldNow.current, reply: replyNow.current })
  const changeHeld = (next: Held[]) => {
    heldNow.current = next
    setHeld(next)
  }

  // A picture taken out of the text before the box was left is not wanted any more.
  useEffect(
    () => () => {
      const stray = heldNow.current.filter((h) => h.inline && !bodyNow.current.includes(fileHref(h.file)))
      if (!stray.length) return
      discardHeld(stray.map((h) => h.file.id))
      heldNow.current = heldNow.current.filter((h) => !stray.includes(h))
      write()
    },
    [], // eslint-disable-line react-hooks/exhaustive-deps
  )

  const keep = async (file: File, inline: boolean) => {
    const uploaded = await uploadFile(issueKey, file, { hold: true })
    if (uploaded) {
      changeHeld([...heldNow.current, { file: uploaded, inline }])
      write()
    }
    return uploaded
  }
  const editor = useRichEditor({
    content: '',
    label: 'Comment',
    placeholder: COMMENT_PLACEHOLDER,
    onChange: (md) => {
      bodyNow.current = md
      setEmpty(!md && !chips(heldNow.current).length)
      write()
    },
    onSubmit: () => send(),
    uploader: keep,
  })
  const chips = (all: Held[]) => all.filter((h) => !h.inline)
  const shown = chips(held)
  const box = useRef<HTMLDivElement>(null)

  // Choosing a comment to answer brings the box into view with the caret in it.
  useEffect(() => {
    if (!reply || !editor || editor.isDestroyed || quietReply.current === reply.id) return
    editor.commands.focus('end')
    box.current?.closest('.composer-box')?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
  }, [reply?.id, editor]) // eslint-disable-line react-hooks/exhaustive-deps

  // The draft, or a comment that did not go, comes into the box: before anything typed since.
  useEffect(() => {
    // A box that comes up late is handed an editor that is already gone, then its successor.
    if (!editor || editor.isDestroyed) return
    let here = true
    const dropGone = async (files: Held[]) => {
      const lost = await goneAmong(files.map((h) => h.file))
      // Gone from the box meanwhile (sent, removed) is nothing to tell.
      const named = lost.filter((f) => heldNow.current.some((h) => h.file.id === f.id))
      if (!here || !named.length) return
      const ids = new Set(named.map((f) => f.id))
      releaseFiles([...ids])
      changeHeld(heldNow.current.filter((h) => !ids.has(h.file.id)))
      takeOutFiles(editor, ids)
      setEmpty(!bodyNow.current && !chips(heldNow.current).length)
      setGone(named.map((f) => f.name))
      write()
    }
    const takeIn = (back: CommentDraft) => {
      const now = { body: bodyNow.current, files: heldNow.current, reply: replyNow.current as ReplyTarget | null }
      const all = together(back, now.body || now.files.length ? now : undefined)
      for (const h of all.files) holdFile(h.file.id)
      changeHeld(all.files)
      if (!now.body) setMarkdown(editor, all.body)
      else if (all.body !== now.body) prependMarkdown(editor, back.body)
      bodyNow.current = markdownOf(editor)
      setEmpty(!bodyNow.current && !chips(all.files).length)
      if (all.reply && !replyNow.current) {
        quietReply.current = all.reply.id
        replyNow.current = all.reply
        useReply.getState().reply(all.reply)
      }
      void dropGone(all.files)
    }
    const kept = draft.read()
    if (kept) takeIn(kept)
    const off = showsDrafts(draft.key, (failed) => {
      takeIn(failed)
      write()
    })
    return () => {
      here = false
      off()
    }
  }, [editor]) // eslint-disable-line react-hooks/exhaustive-deps

  // A reply chosen or dropped is part of the draft. Not on leaving: the composer drops it then, and the box is gone.
  const replied = useRef(false)
  useEffect(() => {
    if (reply) replied.current = true
    if (replied.current) write()
  }, [reply?.id]) // eslint-disable-line react-hooks/exhaustive-deps

  const send = () => {
    if (!editor || going.length) return
    const body = markdownOf(editor)
    if (!body && !shown.length) return
    // A picture still in the text goes with the comment; one taken out of the text is not wanted any more.
    const kept = held.filter((h) => !h.inline || body.includes(fileHref(h.file)))
    const dropped = held.filter((h) => !kept.includes(h))
    draft.finish()
    quietReply.current = null
    replyNow.current = null
    changeHeld([])
    setGone([])
    editor.commands.clearContent(true)
    bodyNow.current = ''
    setEmpty(true)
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
    changeHeld(heldNow.current.filter((x) => x.file.id !== id))
    setEmpty(!bodyNow.current && !chips(heldNow.current).length)
    write()
  }

  return (
    <div className="composer-main" ref={box}>
      <GoneFiles names={gone} />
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
