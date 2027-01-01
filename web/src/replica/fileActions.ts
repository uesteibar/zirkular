import { create } from 'zustand'
import { api, isAborted, type UploadOptions } from '../api'
import { useSession } from '../session'
import { showToast, showUndo } from '../ui/toast'
import { deleting, undoable, type Undoable } from './actions'
import { KIND } from './reducer'
import type { IssueFile } from './types'
import { heldByText } from './files'
import { commit, commitAfter, localEvent, receiveAnswer, useReplica } from './store'

/** A file on its way up: what the screen shows under the issue's files while it goes. */
export type Uploading = { id: string; issue_key: string; name: string; size: number; type: string; fraction: number; held: boolean }

/**
 * A file uploaded for an issue that does not exist yet (the new-issue dialog). `scope` is the dialog that owns it, standing
 * where an issue key stands for the uploads of an issue; `inline`: the text shows it, so the text decides if it is wanted.
 */
export type PendingFile = IssueFile & { scope: string; inline: boolean }

type UploadStore = {
  items: Uploading[]
  /** Files uploaded for a comment not sent yet: the composer shows them, the issue's list does not. */
  held: Record<string, true>
  /** Files waiting for an issue, by id. Only their uploader can see them, so the replica does not know them. */
  pending: Record<string, PendingFile>
}

export const useUploads = create<UploadStore>(() => ({ items: [], held: {}, pending: {} }))

const me = () => useSession.getState().member!.id
const view = () => useReplica.getState().view

let uploadCount = 0
const running = new Map<string, AbortController>()

const patchItem = (id: string, change: Partial<Uploading>) =>
  useUploads.setState((s) => ({ items: s.items.map((i) => (i.id === id ? { ...i, ...change } : i)) }))

/** A file on its way: a row for the screen, an abort for the person, and `done` with what the server answered. */
async function run<T>(scope: string, file: File, hold: boolean, send: (opts: UploadOptions) => Promise<T>, done: (sent: T) => IssueFile) {
  const id = `upload-${++uploadCount}`
  const controller = new AbortController()
  running.set(id, controller)
  useUploads.setState((s) => ({ items: [...s.items, { id, issue_key: scope, name: file.name, size: file.size, type: file.type, fraction: 0, held: hold }] }))
  try {
    return done(await send({ signal: controller.signal, onProgress: (fraction) => patchItem(id, { fraction }) }))
  } catch (e) {
    if (!isAborted(e)) showToast(e instanceof Error ? e.message : 'The upload failed', 'x')
    return null
  } finally {
    running.delete(id)
    useUploads.setState((s) => ({ items: s.items.filter((i) => i.id !== id) }))
  }
}

/**
 * Upload one file to an issue. Resolves to the file once the server has it and the replica shows it,
 * or to null after a toast saying why (nothing is left behind). `hold`: it is for a comment still being written.
 * `scope`: what the upload is listed under while it goes, when that is not the issue.
 */
export function uploadFile(issueKey: string, file: File, opts: { hold?: boolean; scope?: string } = {}) {
  return run(
    opts.scope ?? issueKey,
    file,
    !!opts.hold,
    (o) => api.uploadFile(issueKey, file, o),
    (sent) => {
      // Held before the replica shows it, so the issue's list never shows it for a moment.
      if (opts.hold) holdFile(sent.file.id)
      receiveAnswer(sent.events)
      return sent.file
    },
  )
}

/**
 * Upload one file for an issue that is not made yet. It is the dialog's (`scope`) until `keepPending` hands it to the
 * issue, or the dialog goes. Progress and cancel are those of any upload.
 */
export function uploadPending(scope: string, file: File, inline: boolean) {
  return run(
    scope,
    file,
    false,
    (o) => api.uploadPendingFile(file, o),
    (sent) => {
      const waiting: PendingFile = { ...sent.file, issue_key: '', scope, inline: heldByText(inline, sent.file) }
      useUploads.setState((s) => ({ pending: { ...s.pending, [waiting.id]: waiting } }))
      return waiting
    },
  )
}

/** The files a dialog holds now. */
export const pendingOf = (scope: string) => Object.values(useUploads.getState().pending).filter((f) => f.scope === scope)

/** Delete files nobody wants. Silent, and a failure is fine: the server's sweep expires what is left. */
function deletePending(ids: string[]) {
  useUploads.setState((s) => {
    const pending = { ...s.pending }
    for (const id of ids) delete pending[id]
    return { pending }
  })
  // One that an issue has by now (created from another page) is the issue's.
  for (const id of ids) if (!view().files[id]) api.removeFile(id).catch(() => {})
}

/** The dialog lets go of files that stay on the server: its draft holds them. */
export function releasePending(ids: string[]) {
  useUploads.setState((s) => {
    const pending = { ...s.pending }
    for (const id of ids) delete pending[id]
    return { pending }
  })
}

/** The files of a draft, back in the dialog `scope`. */
export function restorePending(scope: string, files: PendingFile[]) {
  if (!files.length) return
  useUploads.setState((s) => ({ pending: { ...s.pending, ...Object.fromEntries(files.map((f) => [f.id, { ...f, scope }])) } }))
}

/** One file taken out of the dialog. */
export function removePending(id: string) {
  deletePending([id])
}

/** The dialog closed without an issue: its uploads stop and its files are deleted. */
export function discardPending(scope: string) {
  cancelUploads(scope)
  deletePending(pendingOf(scope).map((f) => f.id))
}

/** The issue was made with the files `keep`: the dialog lets go of them, and deletes the rest. */
export function keepPending(scope: string, keep: string[]) {
  const kept = new Set(keep)
  const mine = pendingOf(scope)
  useUploads.setState((s) => {
    const pending = { ...s.pending }
    for (const f of mine) if (kept.has(f.id)) delete pending[f.id]
    return { pending }
  })
  deletePending(mine.filter((f) => !kept.has(f.id)).map((f) => f.id))
}

/** Stop the uploads of one issue (the person left it), or the one upload `id`. Silent: it was on purpose. */
export function cancelUploads(issueKey: string) {
  for (const item of useUploads.getState().items) if (item.issue_key === issueKey) running.get(item.id)?.abort()
}

export function cancelUpload(id: string) {
  running.get(id)?.abort()
}

export function holdFile(id: string) {
  useUploads.setState((s) => ({ held: { ...s.held, [id]: true } }))
}

export function releaseFiles(ids: string[]) {
  useUploads.setState((s) => {
    const held = { ...s.held }
    for (const id of ids) delete held[id]
    return { held }
  })
}

/** A file taken out, here with its own words if any: the screen forgets it at once and the DELETE goes out. */
function takeOut(id: string): Undoable | null {
  const file = view().files[id]
  if (!file) return null
  const sent = commit(
    [localEvent(me(), KIND.fileRemoved, file.issue_key, file)],
    deleting(KIND.fileRemoved, id, () => api.removeFile(id, { attached: true })),
  )
  return undoable(sent, (sent) => commitAfter(sent, [localEvent(me(), KIND.fileRestored, file.issue_key, file)], () => api.restoreFile(id)))
}

/** Remove a file from an issue. The Undo is a real restore: the server keeps it for a while. */
export function removeFile(id: string): Undoable | null {
  return takeOut(id)
}

/** Files uploaded for a comment that was never sent go away, without a toast: nobody asked to keep them. */
export function discardHeld(ids: string[]) {
  releaseFiles(ids)
  // One that a comment has by now (sent from another page) is the comment's.
  for (const id of ids) if (!view().files[id]?.comment_id) takeOut(id)
}

/** The toast after a removal, with the Undo. */
export function removeFileWithUndo(id: string) {
  const file = view().files[id]
  const pending = removeFile(id)
  if (file && pending) showUndo(`${file.name} removed`, 'trash-2', pending)
}

/** Upload several files, one after the other would be slow: they go together. */
export function uploadFiles(issueKey: string, files: File[], opts: { hold?: boolean } = {}) {
  return Promise.all(files.map((f) => uploadFile(issueKey, f, opts)))
}
