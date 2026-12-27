import type { Editor } from '@tiptap/core'
import { useEffect, useRef, useState } from 'react'
import { takeOutFiles } from '../editor/fileUploads'
import { cancelUploads, discardPending, keepPending, pendingOf, releasePending, restorePending, type PendingFile } from '../replica/fileActions'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import { showToast } from '../ui/toast'
import { goneText } from '../views/GoneFiles'
import { creatingNow, goneAmong, madeBy, newIssueDraft, offerUndiscard, sendAs, worthKeeping, type Creating, type NewIssueDraft } from '../views/unsent'
import { workspaceLeft } from './workspace'

const READ_AGAIN = new Set(['preview', 'due', 'repeat'])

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
    // The create got there, and the page was gone before it heard: an issue has one of its files, or one of its title is new.
    const { view } = useReplica.getState()
    const there = draft?.creating && madeBy(view, useSession.getState().member?.id, draft.creating)
    if (!draft || (!there && !draft.files.some((f) => view.files[f.id]))) return draft
    slot.finish()
    return undefined
  })
  const [gone, setGone] = useState<string[]>([])
  /** What the dialog showed before anything was done in it: opening must not write over a newer draft. */
  const opened = useRef<string | null>(null)
  const changed = useRef(false)
  // The create the draft opened with, not heard of yet: the replica may still be catching up.
  const awaited = useRef(saved?.creating)
  const me = useSession((s) => s.member?.id)
  const arrived = useReplica((s) => (awaited.current && !changed.current ? madeBy(s.view, me, awaited.current) : undefined))

  const closed = useRef(false)
  /** What the create went out as, so that a second try of the same writes nothing (law 40). */
  const send = useRef(saved?.send)

  useEffect(() => {
    closed.current = false
    restorePending(scope, saved?.files ?? [])
    // Closed, any way: the files the draft holds stay on the server, and the rest are deleted.
    return () => {
      closed.current = true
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
    // The preview of a repeat rule, and the date and repeat the words say, are read again at each opening: that is no change.
    const said = JSON.stringify(shown, (k, v) => (READ_AGAIN.has(k) ? undefined : v))
    opened.current ??= said
    if (said === opened.current && !changed.current) return
    changed.current = true
    slot.write({ ...shown, send: send.current })
  }

  /**
   * Takes off the files the server no longer has, and says which. Resolves to whether it said so. `sent` are the files
   * of a refused create: a dialog closed by then has let go of them, and a toast says it.
   */
  const dropGone = async (editor: Editor, sent?: PendingFile[]) => {
    const lost = await goneAmong(sent ?? pendingOf(scope))
    if (closed.current || editor.isDestroyed) {
      if (!sent || !lost.length) return false
      showToast(goneText(lost.map((f) => f.name)), 'x')
      return true
    }
    const here = new Set(pendingOf(scope).map((f) => f.id))
    const named = lost.filter((f) => here.has(f.id))
    if (!named.length) return false
    const ids = named.map((f) => f.id)
    releasePending(ids)
    takeOutFiles(editor, new Set(ids))
    setGone(named.map((f) => f.name))
    return true
  }

  /** The issue was made from `files`, using `used` of them: the draft is gone, and the others are deleted. */
  const made = (files: PendingFile[], used: string[]) => {
    awaited.current = undefined
    send.current = undefined
    slot.finish()
    // A dialog closed meanwhile let go of them.
    restorePending(scope, files)
    keepPending(scope, used)
  }

  /** The dialog starts over: what it held is no longer its draft. */
  const startOver = () => {
    slot.finish()
    opened.current = null
    changed.current = false
    awaited.current = undefined
    send.current = undefined
    setGone([])
  }

  /** `shown` is what the dialog holds: it can be brought back until the toast is gone. */
  const discard = (shown: Omit<NewIssueDraft, 'files'>) => {
    const content = { ...shown, files: pendingOf(scope) }
    // Sent from another page: its files are on the issue, and there is nothing to bring back.
    const sent = slot.sent()
    const offer = !sent && worthKeeping(content)
    cancelUploads(scope)
    if (sent || offer) releasePending(content.files.map((f) => f.id))
    else discardPending(scope)
    startOver()
    if (offer) offerUndiscard(content)
  }

  /** The create the dialog opened with turned out to have made its issue: nothing of it is a draft any more. */
  const alreadyMade = () => {
    releasePending(pendingOf(scope).map((f) => f.id))
    startOver()
  }

  /**
   * A create of `body` goes out: noted on the draft, so a reload finds out whether it got there. Returns its key, the
   * one it went out with before unless any of it has changed. Labels and files count as sets, as the server has them.
   */
  const creating = (what: Omit<Creating, 'had'>, body: object) => {
    awaited.current = undefined
    slot.creating(creatingNow(useReplica.getState().view, what))
    const said = JSON.stringify([what.kind, what.project, body], (k, v) => ((k === 'labels' || k === 'files') && Array.isArray(v) ? [...v].sort() : v))
    send.current = sendAs(send.current, said)
    slot.sentAs(send.current)
    return send.current.key
  }
  /** The server said no: whatever shows up later was not made by this. */
  const refused = () => slot.creating(undefined)

  return { saved, gone, arrived, keep, dropGone, made, discard, alreadyMade, creating, refused }
}
