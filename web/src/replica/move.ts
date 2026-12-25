import type { IssuePatch, MoveBody } from '../api'
import { columnOf } from './place'
import { rankFor, slotRange, type Placement } from './rank'
import type { Issue, Replica, Status } from './types'

/** What a lane of a grouped board stands for, as a card in it has it: an epic or an assignee. */
export type Lane = Pick<IssuePatch, 'epic_id' | 'assignee_id'>

/** Where a card or row was dropped: its status, the lane's own fields, and the neighbors. */
export type Drop = Placement & {
  status: Status
  /** What the lane the drop landed in sets: an epic or an assignee. */
  lane?: Lane
  /** The project of the lane the drop landed in, when the lane stands for one. */
  project?: string
}

/** Moving an issue between projects does not exist: a project lane takes only its own issues. */
export const staysInProject = (issue: Pick<Issue, 'project_id'>, project?: string) => !project || issue.project_id === project

export type MovePlan = {
  /** The one `move` call, if the issue changes status or place. */
  move: MoveBody | null
  /** The PATCH for what the lane changes, if anything. */
  patch: IssuePatch | null
  /** The rank to show until the log delivers the real one. */
  rank: string | null
}

/**
 * What a drop asks of the server: one `move` for status and place, plus a PATCH
 * when the lane changes the epic or the assignee. `null` when nothing changes.
 */
export function planMove(r: Replica, key: string, drop: Drop): MovePlan | null {
  const issue = r.issues[key]
  if (!issue || !staysInProject(issue, drop.project)) return null
  const statusChanged = drop.status !== issue.status
  const column = columnOf(r, issue.project_id, drop.status).filter((i) => i.key !== key)
  const placement: Placement = {}
  if (drop.before !== undefined) placement.before = drop.before
  if (drop.after !== undefined) placement.after = drop.after
  // A neighbor the server would refuse is no neighbor: the issue goes first.
  const usable = slotRange(column, placement) ? placement : {}
  const rank = rankFor(column, usable, statusChanged ? null : issue.rank)

  const patch: IssuePatch = {}
  if (drop.lane && 'epic_id' in drop.lane && drop.lane.epic_id !== issue.epic_id) patch.epic_id = drop.lane.epic_id ?? null
  if (drop.lane && 'assignee_id' in drop.lane && drop.lane.assignee_id !== issue.assignee_id)
    patch.assignee_id = drop.lane.assignee_id ?? null

  const hasNeighbor = usable.before !== undefined || usable.after !== undefined
  // Without a neighbor in the same status there is nothing to order against.
  const moves = statusChanged || (hasNeighbor && rank !== null)
  const move: MoveBody | null = moves ? { ...usable, ...(statusChanged ? { status: drop.status } : {}) } : null
  const hasPatch = Object.keys(patch).length > 0
  if (!move && !hasPatch) return null
  return { move, patch: hasPatch ? patch : null, rank: moves ? (rank ?? issue.rank) : null }
}
