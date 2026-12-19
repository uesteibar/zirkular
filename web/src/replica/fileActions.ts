import { create } from 'zustand'
import { api, isAborted } from '../api'
import { useSession } from '../session'
import { showToast } from '../ui/toast'
import { deleting, undoable, type Undoable } from './actions'
import { KIND } from './reducer'
import { commit, commitAfter, localEvent, receiveEvents, useReplica } from './store'

/** A file on its way up: what the screen shows under the issue's files while it goes. */
export type Uploading = { id: string; issue_key: string; name: string; size: number; type: string; fraction: number; held: boolean }

type UploadStore = {
  items: Uploading[]
  /** Files uploaded for a comment not sent yet: the composer shows them, the issue's list does not. */
  held: Record<string, true>
}

export const useUploads = create<UploadStore>(() => ({ items: [], held: {} }))

const me = () => useSession.getState().member!.id
const view = () => useReplica.getState().view

let uploadCount = 0
const running = new Map<string, AbortController>()

const patchItem = (id: string, change: Partial<Uploading>) =>
  useUploads.setState((s) => ({ items: s.items.map((i) => (i.id === id ? { ...i, ...change } : i)) }))

/**
 * Upload one file to an issue. Resolves to the file once the server has it and the replica shows it,
 * or to null after a toast saying why (nothing is left behind). `hold`: it is for a comment still being written.
 */
export async function uploadFile(issueKey: string, file: File, opts: { hold?: boolean } = {}) {
  const id = `upload-${++uploadCount}`
  const controller = new AbortController()
  running.set(id, controller)
  useUploads.setState((s) => ({ items: [...s.items, { id, issue_key: issueKey, name: file.name, size: file.size, type: file.type, fraction: 0, held: !!opts.hold }] }))
  try {
    const sent = await api.uploadFile(issueKey, file, { signal: controller.signal, onProgress: (fraction) => patchItem(id, { fraction }) })
    // Held before the log delivers it, so the issue's list never shows it for a moment.
    if (opts.hold) holdFile(sent.attachment.id)
    receiveEvents(sent.events)
    return sent.attachment
  } catch (e) {
    if (!isAborted(e)) showToast(e instanceof Error ? e.message : 'The upload failed', 'x')
    return null
  } finally {
    running.delete(id)
    useUploads.setState((s) => ({ items: s.items.filter((i) => i.id !== id) }))
  }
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
    [localEvent(me(), KIND.attachmentRemoved, file.issue_key, file)],
    deleting(() => api.removeFile(id), (r) => !!r.files[id]),
  )
  return undoable(sent, (sent) => commitAfter(sent, [localEvent(me(), KIND.attachmentRestored, file.issue_key, file)], () => api.restoreFile(id)))
}

/** Remove a file from an issue. The Undo is a real restore: the server keeps it for a while. */
export function removeFile(id: string): Undoable | null {
  return takeOut(id)
}

/** Files uploaded for a comment that was never sent go away, without a toast: nobody asked to keep them. */
export function discardHeld(ids: string[]) {
  releaseFiles(ids)
  for (const id of ids) takeOut(id)
}

/** The toast after a removal, with the Undo. */
export function removeFileWithUndo(id: string) {
  const file = view().files[id]
  const pending = removeFile(id)
  if (file && pending) showToast(`${file.name} removed`, 'trash-2', () => void pending.undo())
}

/** Upload several files, one after the other would be slow: they go together. */
export function uploadFiles(issueKey: string, files: File[], opts: { hold?: boolean } = {}) {
  return Promise.all(files.map((f) => uploadFile(issueKey, f, opts)))
}
