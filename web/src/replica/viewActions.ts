import { api, type ViewBody, type ViewPatch, type Written } from '../api'
import { useSession } from '../session'
import { startAction } from '../shell/action'
import { showToast } from '../ui/toast'
import { deleting, undoable, type Undoable } from './actions'
import { between } from './rank'
import { KIND } from './reducer'
import { projectViews } from './select'
import { commit, commitAfter, localEvent, receiveAnswer, useReplica } from './store'
import type { View } from './types'

/** What the server takes for a name. */
export const VIEW_NAME_MAX = 80
const COPY_SUFFIX = ' copy'

const me = () => useSession.getState().member!.id
const view = () => useReplica.getState().view

const failed = (e: unknown, otherwise: string) => showToast(e instanceof Error ? e.message : otherwise, 'x')

/** Make a view, last in its project. Resolves to its id once the server has made it, or `null` after a toast. */
export async function createView(projectId: string, body: ViewBody, key?: string): Promise<string | null> {
  try {
    const made = await api.createView(projectId, body, key)
    receiveAnswer(made.events)
    return made.view.id
  } catch (e) {
    failed(e, 'Could not create the view')
    return null
  }
}

/** The local event of `patch`, with `rank` for a move. Only what changes is in it. */
function changeOf(v: View, { name, filters, display }: ViewPatch, rank?: string) {
  const to = { name, filters, rank }
  const fields = (['name', 'filters', 'rank'] as const).filter((f) => to[f] !== undefined)
  return localEvent(me(), KIND.viewUpdated, null, {
    id: v.id,
    ...Object.fromEntries(fields.map((f) => [f, { from: v[f], to: to[f] }])),
    ...(display ? { display: { from: v.display, to: display } } : {}),
  })
}

export async function updateView(id: string, patch: ViewPatch): Promise<boolean> {
  const v = view().views[id]
  return !!v && commit([changeOf(v, patch)], () => api.updateView(id, patch))
}

/** One place to the left (-1) or to the right (1), when there is one. */
export async function moveView(id: string, by: -1 | 1): Promise<boolean> {
  const v = view().views[id]
  const all = v ? projectViews(view(), v.project_id) : []
  const at = all.findIndex((x) => x.id === id)
  const beside = all[at + by]
  if (!v || !beside) return false
  const beyond = all[at + 2 * by]?.rank ?? null
  const rank = by < 0 ? between(beyond, beside.rank) : between(beside.rank, beyond)
  const patch = by < 0 ? { before: beside.id } : { after: beside.id }
  return commit([changeOf(v, {}, rank)], () => api.updateView(id, patch), false, { names: [beside.id] })
}

/** The view goes and the DELETE goes out at once; its issues stay. Undo restores it. */
export function deleteView(id: string): Undoable | null {
  const v = view().views[id]
  if (!v) return null
  const sent = commit([localEvent(me(), KIND.viewDeleted, null, v)], deleting(KIND.viewDeleted, id, () => api.deleteView(id)))
  return undoable(sent, (sent) => commitAfter(sent, [localEvent(me(), KIND.viewRestored, null, v)], () => api.restoreView(id)))
}

const copyName = (name: string) => [...(name + COPY_SUFFIX)].slice(0, VIEW_NAME_MAX).join('').trim()

/** A copy of what is saved, right after the view. Resolves to its id, or `null` after a toast. */
export async function duplicateView(id: string): Promise<string | null> {
  const v = view().views[id]
  if (!v) return null
  const act = startAction()
  let made: Written & { view: View }
  try {
    made = await api.createView(v.project_id, { name: copyName(v.name), filters: v.filters, display: v.display })
  } catch (e) {
    failed(e, 'Could not duplicate the view')
    return null
  }
  // A new view goes last. Both answers show together, so that its pill appears in its place.
  const moved = await act.send(() => api.updateView(made.view.id, { after: id })).catch((e: unknown) => (failed(e, 'Could not move the copy'), { events: [] }))
  receiveAnswer([...made.events, ...moved.events])
  return made.view.id
}
