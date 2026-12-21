import type { Occurrence } from '../../api'
import type { Issue, Replica } from '../../replica/types'
import { nextRows } from '../../ui/repeat'
import { shortDay } from './days'

const UPCOMING_KEY_PREFIX = 'upcoming:'
/** A new copy goes first in its project's Todo, so an upcoming one sorts before every rank. */
const UPCOMING_RANK = ''

/** An upcoming row: a recurrence's first period on a day without a copy, standing for all its periods that day. */
export type UpcomingIssue = Issue & { periods: number; last_at: number }

export const isUpcoming = (issue: Issue): issue is UpcomingIssue => issue.key.startsWith(UPCOMING_KEY_PREFIX)

const madeKey = (recurrenceId: string, at: number) => `${recurrenceId}@${at}`

/**
 * Daily's rows for the periods that have no copy yet, each as the issue it will become: the template as this
 * replica has it, due on the period's day. Queued periods never show: the open copy stands for them. A period
 * whose copy exists here, or whose recurrence is paused or gone here, is dropped before the server answers again.
 * A recurrence shows once a day, however many periods it has then.
 */
export function upcomingIssues(occurrences: Occurrence[], view: Pick<Replica, 'recurrences' | 'issues'>): UpcomingIssue[] {
  const made = new Set<string>()
  for (const issue of Object.values(view.issues)) {
    if (issue.recurrence_id && issue.occurrence_at !== undefined) made.add(madeKey(issue.recurrence_id, issue.occurrence_at))
  }
  const rows = new Map<string, UpcomingIssue>()
  for (const o of occurrences) {
    const rec = view.recurrences[o.recurrence_id]
    if (o.queued || !rec || rec.paused || made.has(madeKey(o.recurrence_id, o.at))) continue
    const day = `${rec.id}/${o.day}`
    const row = rows.get(day)
    if (row) {
      const first = Math.min(row.occurrence_at!, o.at)
      rows.set(day, { ...row, key: UPCOMING_KEY_PREFIX + madeKey(rec.id, first), created_at: first, occurrence_at: first, periods: row.periods + 1, last_at: Math.max(row.last_at, o.at) })
      continue
    }
    rows.set(day, {
      key: UPCOMING_KEY_PREFIX + madeKey(rec.id, o.at),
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
      periods: 1,
      last_at: o.at,
    })
  }
  return [...rows.values()]
}

const lowerFirst = (s: string) => s.charAt(0).toLowerCase() + s.slice(1)

/** The meta of a row standing for several periods, "every 15 minutes · 40 today"; nothing for a single one. */
export function upcomingNote(row: UpcomingIssue, sentence: string, today: string): string | null {
  if (row.periods < 2) return null
  return `${lowerFirst(sentence)} · ${row.periods} ${row.due_date === today ? 'today' : 'that day'}`
}

/** The tooltip: the first and last times of the day's periods, or when its single copy is made, in the rule's zone. */
export function upcomingTip(row: UpcomingIssue, tz: string, today: string): string {
  const [first, last] = nextRows([row.occurrence_at!, row.last_at], tz)
  return row.periods > 1 ? `Repeats · ${first!.time} to ${last!.time}` : `Repeats · created ${shortDay(row.due_date!, today)} at ${first!.time}`
}
