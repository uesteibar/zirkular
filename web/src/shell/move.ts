import { api, ApiError, type MoveOutcome } from '../api'
import { activeClaim } from '../replica/claims'
import { subIssues } from '../replica/relations'
import { keyMoved } from '../replica/renames'
import { commit, receiveAnswer, replicaWorkspace, useReplica } from '../replica/store'
import type { Replica } from '../replica/types'
import { useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { carryCommentDraft } from '../views/unsent'
import { carrySpot } from './fieldSpot'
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
  if (!open) return
  const putBack = carrySpot(open[0])
  goTo(pathIn(workspace).issue(open[1]), { replace: true })
  putBack()
}

/** What a new key takes with it, before the screen shows it. */
function carry(made: string, renamed: [gone: string, came: string][]) {
  for (const [gone, came] of renamed) {
    keyMoved(made, gone, came)
    carryCommentDraft(gone, came)
  }
}

/**
 * Sends the move once the writes already under way for these issues have their answer: the server takes no write
 * for a key that went.
 */
async function sendMove(key: string, project: string) {
  const made = replicaWorkspace()
  let answer: Awaited<ReturnType<typeof api.moveToProject>> | undefined
  let refused: unknown
  const names = [key, ...subIssues(useReplica.getState().view, key)]
  await commit(
    [],
    async () => {
      answer = await api.moveToProject(key, project)
      carry(made, answer.moved.issues.map((i) => [i.from, i.to]))
      return answer
    },
    (e) => (refused = e),
    { names },
  )
  if (!answer) throw refused
  return answer
}

/** Not optimistic: only the server knows the new keys. Throws what it refused. */
export async function moveNow(key: string, project: string) {
  const workspace = currentWorkspace()
  const { issue, moved, events } = await sendMove(key, project)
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
  const made = replicaWorkspace()
  try {
    const { events } = await inWorkspace(workspace, () => api.restoreIssue(old))
    const back = moved.map((i): [string, string] => [i.to, i.from])
    carry(made, back)
    receiveAnswer(events)
    follow(workspace, back)
  } catch (e) {
    showToast(e instanceof ApiError && e.code === CLAIMED ? UNDO_CLAIMED : moveFailure(e), 'x')
  }
}
