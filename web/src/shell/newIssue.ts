import type { NewRecurrence, RecurrencePreview } from '../api'
import type { Complexity } from '../replica/types'
import { dayIn } from '../ui/repeat'
import type { RepeatDraft } from '../ui/RepeatPicker'
import { isAt, ROUTE } from './routes'

/** On My issues a new issue starts assigned to me; everywhere else it starts unassigned. */
export function defaultAssignee(pathname: string, memberId: string | null | undefined): string | null {
  return isAt(ROUTE.my, pathname) ? memberId ?? null : null
}

type Fields = { title: string; description: string; assignee: string | null; epic: string | null; complexity: Complexity | null; labels: string[] }

/** The recurrence a new issue becomes once it is set to repeat: the dialog's fields are its template. */
export function recurrenceOf(repeat: RepeatDraft, f: Fields): NewRecurrence {
  return {
    text: repeat.text,
    ...(repeat.tz ? { tz: repeat.tz } : {}),
    title: f.title,
    ...(f.description ? { description: f.description } : {}),
    ...(f.assignee ? { assignee_id: f.assignee } : {}),
    ...(f.epic ? { epic_id: f.epic } : {}),
    ...(f.complexity ? { complexity: f.complexity } : {}),
    ...(f.labels.length ? { labels: f.labels } : {}),
  }
}

/** The day the first copy is due: its period's calendar day in the rule's zone. */
export function firstDay(preview: RecurrencePreview): string | null {
  const [first] = preview.next
  return first === undefined ? null : dayIn(first, preview.tz)
}
