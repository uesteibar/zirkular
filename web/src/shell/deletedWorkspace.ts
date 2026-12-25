import { api } from '../api'
import { remember, stored } from '../ui/state'
import { dismissKey, showToast } from '../ui/toast'
import { goTo } from './navigator'
import { pathIn } from './routes'
import { putWorkspace } from './workspaces'

/** How long the server can still restore a deleted workspace. */
export const RESTORE_MS = 10 * 60_000

const DELETED_KEY = 'zk-deleted-workspace'

export type DeletedWorkspace = { slug: string; name: string; at: number }

/** The deleted workspace kept as `raw`, while it can still come back. */
export function restorable(raw: string, now: number): DeletedWorkspace | null {
  try {
    const kept = JSON.parse(raw) as DeletedWorkspace | null
    return kept?.slug && now - kept.at < RESTORE_MS ? kept : null
  } catch {
    return null
  }
}

export const lastDeleted = () => restorable(stored(DELETED_KEY, ''), Date.now())

/** Whether this page already showed the Undo of the one deleted last: once for each load is enough. */
let offered = false

export function rememberDeleted({ slug, name }: { slug: string; name: string }) {
  offered = false
  remember(DELETED_KEY, JSON.stringify({ slug, name, at: Date.now() } satisfies DeletedWorkspace))
}

/** Names the message with the Undo of a deleted workspace. */
const deletedToast = (slug: string) => `deleted:${slug}`

export const forgetDeleted = () => remember(DELETED_KEY, '')

/** The Undo of a deleted workspace. It is shown in the next one, and again after a reload while the server can still restore it. */
export function offerRestore() {
  const deleted = lastDeleted()
  if (!deleted || offered) return
  offered = true
  showToast(`${deleted.name} deleted`, 'trash-2', () => void restoreDeleted(deleted), undefined, deletedToast(deleted.slug))
}

export async function restoreDeleted({ slug, name }: DeletedWorkspace) {
  try {
    const { workspace } = await api.restoreWorkspace(slug)
    putWorkspace(workspace)
    forgetDeleted()
    // Restored by another button: its Undo has nothing left to do.
    dismissKey(deletedToast(slug))
    goTo(pathIn(workspace.slug).settings)
    showToast(`${name} restored`)
  } catch (e) {
    showToast(e instanceof Error ? e.message : `Could not restore ${name}`, 'x')
  }
}
