import { api, ApiError, type MoveOutcome } from '../api'
import { activeClaim } from '../replica/claims'
import { subIssues } from '../replica/relations'
import { receiveAnswer, useReplica } from '../replica/store'
import type { Replica } from '../replica/types'
import { useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { goTo } from './navigator'
import { pathIn } from './routes'
import { currentWorkspace, inWorkspace } from './workspace'

export const MOVE_ICON = 'folder-input'
export const MOVE_LABEL = 'Move to project…'

export const moveFailure = (e: unknown) => (e instanceof Error ? e.message : 'Could not move the issue')

/**
 * Why the issue cannot move now, or null: someone has claimed it, or a sub-issue that would move along (law 37).
 * The server refuses the same way; this says so before anyone asks.
 */
export function moveHold(view: Replica, key: string, now: number): string | null {
  for (const k of [key, ...subIssues(view, key)]) {
    const issue = view.issues[k]
    const claim = issue && activeClaim(issue, now)
    if (claim) return `${view.members[claim.member]?.name ?? 'Someone'} is working on ${k === key ? 'it' : k}`
  }
  return null
}

/** A pick in "Move to project…": the issue moves at once, or after a question when sub-issues go with it. */
export function pickProject(key: string, project: string) {
  const view = useReplica.getState().view
  const issue = view.issues[key]
  if (!issue || issue.project_id === project) return
  if (subIssues(view, key).length) useUi.getState().setMoving({ key, project })
  else moveNow(key, project).catch((e) => showToast(moveFailure(e), 'x'))
}

/**
 * Someone on the page of a key that went follows it to the one that came, and the page is replaced. Anyone else (a
 * board, a list, Daily, the Inbox) stays where they are.
 */
function follow(workspace: string, renamed: [gone: string, came: string][]) {
  const open = renamed.find(([gone]) => globalThis.location?.pathname === pathIn(workspace).issue(gone))
  if (open) goTo(pathIn(workspace).issue(open[1]), { replace: true })
}

/** Not optimistic: only the server knows the new keys. Throws what it refused. */
export async function moveNow(key: string, project: string) {
  const workspace = currentWorkspace()
  const { issue, moved, events } = await api.moveToProject(key, project)
  receiveAnswer(events)
  follow(workspace, moved.issues.map((i) => [i.from, i.to]))
  const name = useReplica.getState().view.projects[issue.project_id]?.name
  const subs = moved.issues.length - 1
  const along = subs ? ` · ${subs} ${subs === 1 ? 'sub-issue' : 'sub-issues'}` : ''
  showToast(`Moved to ${name} as ${issue.key}${along}`, MOVE_ICON, () => void undoMove(workspace, key, moved.issues))
}

const CLAIMED = 'claimed'
/** The server's own sentence for this can name a tool for agents (`release_issue`). */
const UNDO_CLAIMED = 'The move cannot be undone while an issue in it is claimed'

async function undoMove(workspace: string, old: string, moved: MoveOutcome['issues']) {
  try {
    const { events } = await inWorkspace(workspace, () => api.restoreIssue(old))
    receiveAnswer(events)
    follow(workspace, moved.map((i) => [i.to, i.from]))
  } catch (e) {
    showToast(e instanceof ApiError && e.code === CLAIMED ? UNDO_CLAIMED : moveFailure(e), 'x')
  }
}
