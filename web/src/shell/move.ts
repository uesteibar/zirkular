import { api } from '../api'
import { subIssues } from '../replica/relations'
import { receiveEvents, useReplica } from '../replica/store'
import { useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { goTo } from './navigator'
import { issueAt, pathIn } from './routes'
import { currentWorkspace, inWorkspace } from './workspace'

export const MOVE_ICON = 'folder-input'
export const MOVE_LABEL = 'Move to project…'

export const moveFailure = (e: unknown) => (e instanceof Error ? e.message : 'Could not move the issue')

/** A pick in "Move to project…": the issue moves at once, or after a question when sub-issues go with it. */
export function pickProject(key: string, project: string) {
  const view = useReplica.getState().view
  const issue = view.issues[key]
  if (!issue || issue.project_id === project) return
  if (subIssues(view, key).length) useUi.getState().setMoving({ key, project })
  else moveNow(key, project).catch((e) => showToast(moveFailure(e), 'x'))
}

/** To the page of `to`. When the page of `gone` is open, it is replaced. */
const openInstead = (workspace: string, gone: string, to: string) =>
  goTo(pathIn(workspace).issue(to), { replace: issueAt(globalThis.location?.pathname ?? '') === gone })

/** Not optimistic: only the server knows the new keys. Throws what it refused. */
export async function moveNow(key: string, project: string) {
  const workspace = currentWorkspace()
  const { issue, moved, events } = await api.moveToProject(key, project)
  receiveEvents(events)
  openInstead(workspace, key, issue.key)
  const name = useReplica.getState().view.projects[issue.project_id]?.name
  const subs = moved.issues.length - 1
  const along = subs ? ` · ${subs} ${subs === 1 ? 'sub-issue' : 'sub-issues'}` : ''
  showToast(`Moved to ${name} as ${issue.key}${along}`, MOVE_ICON, () => void undoMove(workspace, key, issue.key))
}

async function undoMove(workspace: string, old: string, moved: string) {
  try {
    const { events } = await inWorkspace(workspace, () => api.restoreIssue(old))
    receiveEvents(events)
    openInstead(workspace, moved, old)
  } catch (e) {
    showToast(moveFailure(e), 'x')
  }
}
