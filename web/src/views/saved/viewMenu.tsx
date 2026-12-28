import { projectViews } from '../../replica/select'
import { useReplica } from '../../replica/store'
import type { View } from '../../replica/types'
import { deleteView, duplicateView, moveView } from '../../replica/viewActions'
import { goTo } from '../../shell/navigator'
import { issuesPageAt, path } from '../../shell/routes'
import { workspaceLeft } from '../../shell/workspace'
import { copyPageLink } from '../../ui/clipboard'
import { Icon } from '../../ui/icons'
import { openMenu, type MenuItem } from '../../ui/menu'
import { showUndo } from '../../ui/toast'
import { openEditForm } from './page'

type Action = MenuItem & { run: () => void }

const lead = (icon: string) => <Icon name={icon} size="sm" />

/** Views deleted on this device: their page does not say that someone deleted them. */
const deletedHere = new Set<string>()
export const isDeletedHere = (id: string) => deletedHere.has(id)

const isOpen = (id: string) => issuesPageAt(window.location.pathname)?.viewId === id

/** Deletes at once and says so, with an Undo that restores the view, and opens it again if it was open. */
function remove({ id, project_id }: View) {
  const open = isOpen(id)
  const [there, back] = [path.project(project_id), path.view(project_id, id)]
  const left = workspaceLeft()
  deletedHere.add(id)
  if (open) goTo(there, { replace: true })
  const pending = deleteView(id)
  if (!pending) return
  const undo = () => {
    deletedHere.delete(id)
    const restored = pending.undo()
    if (open && !left()) goTo(back)
    return restored
  }
  showUndo('View deleted. Its issues stay', 'trash-2', { sent: pending.sent, undo })
}

async function duplicate({ id, project_id }: View) {
  const left = workspaceLeft()
  const made = await duplicateView(id)
  if (made && !left()) goTo(path.view(project_id, made))
}

function edit({ id, project_id }: View) {
  if (!isOpen(id)) goTo(path.view(project_id, id))
  openEditForm({ projectId: project_id, viewId: id })
}

function actionsOf(view: View): Action[] {
  const all = projectViews(useReplica.getState().view, view.project_id)
  const at = all.findIndex((v) => v.id === view.id)
  return [
    { id: 'edit', label: 'Edit view', lead: lead('pencil'), run: () => edit(view) },
    { id: 'duplicate', label: 'Duplicate', lead: lead('copy'), run: () => void duplicate(view) },
    { id: 'copy-link', label: 'Copy link', lead: lead('link'), run: () => void copyPageLink(path.view(view.project_id, view.id)) },
    ...(at > 0 ? [{ id: 'left', label: 'Move left', lead: lead('arrow-left'), run: () => void moveView(view.id, -1) }] : []),
    ...(at < all.length - 1 ? [{ id: 'right', label: 'Move right', lead: lead('arrow-right'), run: () => void moveView(view.id, 1) }] : []),
    { id: 'delete', label: 'Delete view', lead: lead('trash-2'), divided: true, run: () => remove(view) },
  ]
}

/** The menu of a view's pill. */
export function openViewMenu(id: string, anchor: Element) {
  const view = useReplica.getState().view.views[id]
  if (!view) return
  const actions = actionsOf(view)
  openMenu(anchor, {
    sig: `view-${id}`,
    kind: 'pick',
    title: view.name,
    search: false,
    items: actions.map(({ run: _run, ...item }) => item),
    selected: () => [],
    onPick: (picked) => actions.find((a) => a.id === picked)?.run(),
  })
}
