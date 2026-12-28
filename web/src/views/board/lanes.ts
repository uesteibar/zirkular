import type { Drop } from '../../replica/move'
import { projectsPersonalFirst } from '../../replica/personal'
import { everyEpic } from '../../replica/select'
import type { Issue, Replica, Status } from '../../replica/types'

export const BOARD_COLUMNS: Status[] = ['backlog', 'todo', 'in_progress', 'waiting', 'in_review', 'done']

/** The column a board opens on where only one fits: the first with an issue among those shown, else the first. */
export const openingColumn = (columns: readonly Status[], issues: readonly Pick<Issue, 'status'>[]) =>
  Math.max(0, columns.findIndex((s) => issues.some((i) => i.status === s)))

export const GROUPINGS = ['none', 'epic', 'assignee'] as const
/** The rows of the all-projects page: a project's own page has no use for `project`, and that page no use for `epic`. */
export const ALL_GROUPINGS = ['project', 'none', 'assignee'] as const
export type Grouping = (typeof GROUPINGS)[number] | (typeof ALL_GROUPINGS)[number]
export const GROUPING_LABEL: Record<Grouping, string> = { none: 'None', epic: 'Epic', assignee: 'Assignee', project: 'Project' }

/** The lane of every issue when the board is not split. */
export const ALL_LANE = '_all'
/** The lane of the issues without an epic or an assignee. */
export const NO_LANE = '_none'

export type Lane = {
  id: string
  label: string
  /** The member a lane stands for, to draw their avatar. `undefined` for epic lanes. */
  assignee?: string | null
  /** The project a project lane stands for; a drop on it stays in that project. */
  project?: string
  set: Drop['lane']
  match: (i: Issue) => boolean
}

/** The lanes of the issues a page shows: of one project, or with no `projectId` of every project `me` sees. */
export function laneDefs(r: Replica, projectId: string | undefined, issues: Issue[], by: Grouping, me = ''): Lane[] {
  if (by === 'none') return [{ id: ALL_LANE, label: '', set: undefined, match: () => true }]
  let lanes: Lane[]
  if (by === 'project') {
    lanes = projectsPersonalFirst(r, me).map((p) => ({
      id: p.id,
      label: p.name,
      project: p.id,
      set: undefined,
      match: (i: Issue) => i.project_id === p.id,
    }))
  } else if (by === 'epic') {
    lanes = [
      // An archived epic still holds its issues, so its lane stays while it has some; nothing can be dropped into it.
      ...(projectId ? everyEpic(r, projectId) : []).map((e) => ({
        id: e.id,
        label: e.archived ? `${e.name} (archived)` : e.name,
        set: e.archived ? undefined : { epic_id: e.id },
        match: (i: Issue) => i.epic_id === e.id,
      })),
      { id: NO_LANE, label: 'No epic', set: { epic_id: null }, match: (i: Issue) => !i.epic_id },
    ]
  } else {
    const members = (kind: 'human' | 'agent') =>
      Object.values(r.members)
        .filter((m) => m.kind === kind)
        .sort((a, b) => a.created_at - b.created_at)
    lanes = [
      ...[...members('human'), ...members('agent')].map((m) => ({
        id: m.id,
        label: m.name,
        assignee: m.id,
        set: { assignee_id: m.id },
        match: (i: Issue) => i.assignee_id === m.id,
      })),
      { id: NO_LANE, label: 'No assignee', assignee: null, set: { assignee_id: null }, match: (i: Issue) => !i.assignee_id },
    ]
  }
  // A lane with nothing in it would only take room.
  return lanes.filter((l) => issues.some(l.match))
}

/** What a drop on a lane's cells sets (the epic or the assignee the lane stands for), or stays within (its project). */
export function laneData(lane: Lane) {
  const [field, value] = Object.entries(lane.set ?? {})[0] ?? []
  if (lane.project) return { 'data-project': lane.project }
  return field ? { 'data-set-field': field, 'data-set-value': (value as string | null) ?? '' } : {}
}

/** The key the collapsed state of a lane is stored under. */
export const laneKey = (scope: string, by: Grouping, lane: string) => `${scope}:${by}:${lane}`
export const doneKey = (scope: string) => `${scope}:done`
export const canceledKey = (scope: string) => `${scope}:canceled`
