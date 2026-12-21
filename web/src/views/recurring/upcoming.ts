import { api, type Occurrence } from '../../api'
import type { Recurrence, RecurrenceRead } from '../../replica/types'
import { dayIn } from '../../ui/repeat'
import { addDays } from '../daily/days'

/** How many periods still to come the Upcoming list shows, after the queued ones. */
export const UPCOMING_FUTURE = 5
/** The server answers at most this many days apart in one read. */
const RANGE_DAYS = 62
/** A rule that makes fewer periods than that within a year shows what it has. */
const MAX_WINDOWS = 6

type Fetch = (from: string, to: string, projectId?: string) => Promise<{ occurrences: Occurrence[] }>

/** The recurrence's periods not made yet: every queued one, then the next few. */
export function upcomingOf(occurrences: Occurrence[], id: string): Occurrence[] {
  const mine = occurrences.filter((o) => o.recurrence_id === id)
  return [...mine.filter((o) => o.queued), ...mine.filter((o) => !o.queued).slice(0, UPCOMING_FUTURE)]
}

/**
 * Reads the periods a window at a time, from the first queued one (or today), until enough are found.
 * Queued periods lie in the past, so a long queue starts at most one window back.
 */
export async function loadUpcoming(
  rec: Pick<Recurrence, 'id' | 'project_id' | 'tz'>,
  read: Pick<RecurrenceRead, 'queued' | 'next_at'>,
  today: string,
  fetch: Fetch = api.occurrences,
): Promise<Occurrence[]> {
  const queuedFrom = read.queued > 0 && read.next_at !== null ? dayIn(read.next_at, rec.tz) : today
  let from = queuedFrom < addDays(today, -RANGE_DAYS) ? addDays(today, -RANGE_DAYS) : queuedFrom
  const found: Occurrence[] = []
  for (let k = 0; k < MAX_WINDOWS; k++) {
    const to = addDays(from, RANGE_DAYS)
    found.push(...(await fetch(from, to, rec.project_id)).occurrences.filter((o) => o.recurrence_id === rec.id))
    if (found.filter((o) => !o.queued).length >= UPCOMING_FUTURE) break
    from = addDays(to, 1)
  }
  return upcomingOf(found, rec.id)
}
