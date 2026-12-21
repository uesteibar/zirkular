import type { RecurrenceRead } from '../../replica/types'
import { dayIn } from '../../ui/repeat'
import { shortDay } from '../daily/days'

export type RecurringState = { kind: 'paused' | 'queued' | 'ended' | 'next'; text: string }

type Progress = Pick<RecurrenceRead, 'next_at' | 'queued' | 'ended'>

/**
 * What a recurring issue's row says of it: Paused, the periods waiting, Ended, or the next copy's day.
 * `read` is the server's answer; only Paused is known without it.
 */
export function recurringState(rec: { paused: boolean; tz: string }, read: Progress | undefined, today: string): RecurringState | null {
  if (rec.paused) return { kind: 'paused', text: 'Paused' }
  if (!read) return null
  if (read.queued > 0) return { kind: 'queued', text: `${read.queued} queued` }
  if (read.ended || read.next_at === null) return { kind: 'ended', text: 'Ended' }
  return { kind: 'next', text: `Next ${shortDay(dayIn(read.next_at, rec.tz), today)}` }
}
