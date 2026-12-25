import { between, type Placement } from './rank'
import { byRank } from './select'
import type { Issue, Replica, Status } from './types'

/** Where a card stood: its status, and the cards right above and right below it in that column. */
export type Place = { status: Status; above?: string; below?: string }

/** The issues of a project in one status, top to bottom. */
export const columnOf = (r: Replica, project: string, status: Status): Issue[] =>
  Object.values(r.issues)
    .filter((i) => i.project_id === project && i.status === status)
    .sort(byRank)

export function placeOf(r: Replica, issue: Issue): Place {
  const column = columnOf(r, issue.project_id, issue.status)
  const at = column.findIndex((i) => i.key === issue.key)
  return { status: issue.status, above: column[at - 1]?.key, below: column[at + 1]?.key }
}

/**
 * The way back to `place`: beside one of its neighbours that is still in the column, or on top of it. Never both: with
 * other cards between them by now, the rank halfway can be the one of a card that is there.
 */
export function wayBack(r: Replica, issue: Issue, { status, above, below }: Place): Placement & { status: Status } {
  const column = columnOf(r, issue.project_id, status)
  const there = (key?: string) => column.some((i) => i.key === key)
  if (there(above)) return { status, after: above }
  if (there(below)) return { status, before: below }
  return { status }
}

/** The ranks of issues that go to one status together: on top of the column, each above the one before it, as the server does. */
export function topRanks(r: Replica, issues: Issue[], to: Status): string[] {
  const tops: Record<string, string | null> = {}
  return issues.map(({ project_id: project }) => {
    const top = tops[project] ?? columnOf(r, project, to)[0]?.rank ?? null
    return (tops[project] = between(null, top))
  })
}
