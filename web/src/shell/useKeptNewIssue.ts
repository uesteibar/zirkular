import type { Editor } from '@tiptap/core'
import { useEffect, useRef, useState } from 'react'
import { takeOutFiles } from '../editor/fileUploads'
import { discardPending, keepPending, pendingOf, releasePending, restorePending, type PendingFile } from '../replica/fileActions'
import { useReplica } from '../replica/store'
import { goneAmong, newIssueDraft, type NewIssueDraft } from '../views/unsent'
import { workspaceLeft } from './workspace'

/**
 * The draft behind one opening of the New issue dialog, whose uploads go by `scope`: `saved` is what it opens with, and
 * `keep` stores what it shows.
 */
export function useKeptNewIssue(scope: string) {
  const [slot] = useState(() => newIssueDraft())
  // After a workspace switch the dialog's uploads are forgotten: what it shows then is not what was written.
  const [left] = useState(() => workspaceLeft())
  const [saved] = useState(() => {
    const draft = slot.read()
    // An issue has one of its files: the create got there, and the page was gone before it heard.
    if (!draft?.files.some((f) => useReplica.getState().view.files[f.id])) return draft
    slot.finish()
    return undefined
  })
  const [gone, setGone] = useState<string[]>([])
  /** What the dialog showed before anything was done in it: opening must not write over a newer draft. */
  const opened = useRef<string | null>(null)
  const changed = useRef(false)

  useEffect(() => {
    restorePending(scope, saved?.files ?? [])
    // Closed, any way: the files the draft holds stay on the server, and the rest are deleted.
    return () => {
      const held = new Set(slot.read()?.files.map((f) => f.id))
      // A draft that was sent has its files on its issue.
      const stay = pendingOf(scope).filter((f) => slot.sent() || held.has(f.id))
      releasePending(stay.map((f) => f.id))
      discardPending(scope)
    }
  }, [scope, slot, saved])

  const keep = (content: Omit<NewIssueDraft, 'files'>) => {
    if (left()) return
    const shown = { ...content, files: pendingOf(scope) }
    const said = JSON.stringify(shown)
    opened.current ??= said
    if (said === opened.current && !changed.current) return
    changed.current = true
    slot.write(shown)
  }

  /** Takes off the files the server no longer has, and says which. */
  const dropGone = async (editor: Editor) => {
    const lost = await goneAmong(pendingOf(scope))
    const here = new Set(pendingOf(scope).map((f) => f.id))
    const named = lost.filter((f) => here.has(f.id))
    if (!named.length || editor.isDestroyed) return
    const ids = named.map((f) => f.id)
    releasePending(ids)
    takeOutFiles(editor, new Set(ids))
    setGone(named.map((f) => f.name))
  }

  /** The issue was made from `files`, using `used` of them: the draft is gone, and the others are deleted. */
  const made = (files: PendingFile[], used: string[]) => {
    slot.finish()
    // A dialog closed meanwhile let go of them.
    restorePending(scope, files)
    keepPending(scope, used)
  }

  const discard = () => {
    if (slot.sent()) releasePending(pendingOf(scope).map((f) => f.id))
    discardPending(scope)
    slot.finish()
    opened.current = null
    changed.current = false
    setGone([])
  }

  return { saved, gone, keep, dropGone, made, discard }
}
