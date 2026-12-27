/** A reminder, an issue's due time come, as the page hands it to the desktop app. */
import { dueAt, dueLabel, isoDay } from '../ui/dueDate'

export const DUE_KIND = 'due'

/** The clock where the face of who wrote goes, clean and with the Zirkular mark on it. */
export const CLOCK = '/icons/clock.png'
export const CLOCK_MARKED = '/icons/clock-mark.png'

/** How late a reminder may be and still say "now". */
const DUE_NOW_MS = 5 * 60_000

/** When it was due, by this device's clock and zone: the words of `dueWords` in public/sw.js, which cannot import this. */
export function reminderWords(at: number, now: number): string {
  const due = dueAt(at)
  if (now - at <= DUE_NOW_MS) return `Due now · ${due.time}`
  const today = new Date(now)
  return due.day === isoDay(today) ? `Was due at ${due.time}` : `Was due ${dueLabel(due, today)}`
}
