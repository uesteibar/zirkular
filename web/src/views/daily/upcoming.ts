import type { Occurrence } from '../../api'
import type { Issue, Replica } from '../../replica/types'

const UPCOMING_KEY_PREFIX = 'upcoming:'
/** A new copy goes first in its project's Todo, so an upcoming one sorts before every rank. */
const UPCOMING_RANK = ''

export const isUpcoming = (issue: Issue) => issue.key.startsWith(UPCOMING_KEY_PREFIX)

const madeKey = (recurrenceId: string, at: number) => `${recurrenceId}@${at}`

/**
 * Daily's rows for the periods that have no copy yet, each as the issue it will become: the template as this
 * replica has it, due on the period's day. Queued periods never show: the open copy stands for them. A period
 * whose copy exists here, or whose recurrence is paused or gone here, is dropped before the server answers again.
 */
export function upcomingIssues(occurrences: Occurrence[], view: Pick<Replica, 'recurrences' | 'issues'>): Issue[] {
  const made = new Set<string>()
  for (const issue of Object.values(view.issues)) {
    if (issue.recurrence_id && issue.occurrence_at !== undefined) made.add(madeKey(issue.recurrence_id, issue.occurrence_at))
  }
  const rows: Issue[] = []
  for (const o of occurrences) {
    const rec = view.recurrences[o.recurrence_id]
    if (o.queued || !rec || rec.paused || made.has(madeKey(o.recurrence_id, o.at))) continue
    rows.push({
      key: UPCOMING_KEY_PREFIX + madeKey(o.recurrence_id, o.at),
      project_id: rec.project_id,
      number: 0,
      epic_id: rec.template.epic_id,
      title: rec.template.title,
      description: rec.template.description,
      status: 'todo',
      assignee_id: rec.template.assignee_id,
      due_date: o.day,
      complexity: rec.template.complexity,
      labels: rec.template.labels,
      pull_requests: [],
      rank: UPCOMING_RANK,
      creator_id: rec.maker_id,
      created_at: o.at,
      updated_at: rec.updated_at,
      paused_by: null,
      paused_at: null,
      claim: null,
      recurrence_id: rec.id,
      occurrence_at: o.at,
    })
  }
  return rows
}
