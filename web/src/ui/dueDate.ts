import type { IssuePatch } from '../api'
import type { Issue, Status } from '../replica/types'

/** A due day is a calendar day, `YYYY-MM-DD`, with no zone: these read it as the reader's local day. */
const DAY = /^(\d{4})-(\d{2})-(\d{2})$/
const LOCALE = 'en-US'

export const pad = (n: number) => String(n).padStart(2, '0')

/** The `YYYY-MM-DD` of a local calendar day. */
export const isoDay = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`

function parse(day: string): Date | null {
  const m = DAY.exec(day)
  if (!m) return null
  return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]))
}

/** When something is due, as the reader's own calendar and clock say it. `time` is `HH:MM`, null when only the day counts. */
export type Due = { day: string; time: string | null }
type DueFields = Pick<Issue, 'due_date' | 'due_at'>

/** The local day and clock of a moment. */
export function dueAt(at: number): Due {
  const d = new Date(at)
  return { day: isoDay(d), time: `${pad(d.getHours())}:${pad(d.getMinutes())}` }
}

const knowsZone = (zone: string) => {
  try {
    return !!new Intl.DateTimeFormat(LOCALE, { timeZone: zone })
  } catch {
    return false
  }
}

/**
 * The calendar day of a moment in some zone. The server's list of zones can be newer than the browser's: in a zone it
 * does not know this is the reader's day, which can be one off.
 */
export function dayIn(at: number, zone: string): string {
  if (!knowsZone(zone)) return dueAt(at).day
  const parts = new Intl.DateTimeFormat(LOCALE, { timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(at)
  const part = (type: Intl.DateTimeFormatPartTypes) => parts.find((p) => p.type === type)!.value
  return `${part('year')}-${part('month')}-${part('day')}`
}

/**
 * When an issue is due for the reader. A time is one moment for everyone, so its day and clock come from `due_at`: the
 * stored `due_date` and `due_time` are those of the zone it was set in.
 */
export function dueOf(issue: DueFields): Due | null {
  if (issue.due_at != null) return dueAt(issue.due_at)
  return issue.due_date ? { day: issue.due_date, time: null } : null
}

export const sameDue = (a: Due | null, b: Due | null) => a?.day === b?.day && (a?.time ?? null) === (b?.time ?? null)

/** The moment of a local day and time (ms). A time the clock skips moves forward by the gap, a repeated one is the first. */
export function localMoment(day: string, time: string): number {
  const d = parse(day)!
  return new Date(d.getFullYear(), d.getMonth(), d.getDate(), Number(time.slice(0, 2)), Number(time.slice(3))).getTime()
}

const deviceZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone

/** What a client writes for a choice: with a time always the day, the time and the zone of this device together. */
export function dueWrite(to: Due | null, hadTime: boolean): Pick<IssuePatch, 'due_date' | 'due_time' | 'due_tz'> {
  if (!to) return { due_date: null }
  if (to.time) return { due_date: to.day, due_time: to.time, due_tz: deviceZone() }
  return hadTime ? { due_date: to.day, due_time: null } : { due_date: to.day }
}

const asDue = (due: Due | string): Due => (typeof due === 'string' ? { day: due, time: null } : due)
const withTime = (day: string, { time }: Due) => (time ? `${day}, ${time}` : day)

/** "Dec 20", "Dec 20, 2027" when the year is not the current one, and "Dec 20, 15:00" with a time. */
export function dueLabel(due: Due | string, now = new Date()): string {
  const it = asDue(due)
  const d = parse(it.day)
  if (!d) return withTime(it.day, it)
  const text = d.toLocaleDateString(LOCALE, { month: 'short', day: 'numeric' })
  return withTime(d.getFullYear() === now.getFullYear() ? text : `${text}, ${d.getFullYear()}`, it)
}

/** The full day for a tooltip: "Sunday, December 20, 2026", and the time after it. */
export function dueLong(due: Due | string): string {
  const it = asDue(due)
  return withTime(parse(it.day)?.toLocaleDateString(LOCALE, { weekday: 'long', year: 'numeric', month: 'long', day: 'numeric' }) ?? it.day, it)
}

const CLOSED: Status[] = ['done', 'canceled']

/**
 * Late and still open: with a time from that moment on, without one from the day after. A closed issue is never overdue.
 */
export function isOverdue(issue: DueFields & Pick<Issue, 'status'>, now = new Date()): boolean {
  if (isClosed(issue.status)) return false
  if (issue.due_at != null) return issue.due_at <= now.getTime()
  return !!issue.due_date && issue.due_date < isoDay(now)
}

export const isClosed = (status: Status) => CLOSED.includes(status)

/** The weeks of a month, Monday first: each cell is a `YYYY-MM-DD` or null for padding. `month` counts from 0. */
export function monthGrid(year: number, month: number): (string | null)[][] {
  const lead = (new Date(year, month, 1).getDay() + 6) % 7
  const days = new Date(year, month + 1, 0).getDate()
  const cells: (string | null)[] = [
    ...Array<null>(lead).fill(null),
    ...Array.from({ length: days }, (_, i) => `${year}-${pad(month + 1)}-${pad(i + 1)}`),
  ]
  while (cells.length % 7) cells.push(null)
  return Array.from({ length: cells.length / 7 }, (_, w) => cells.slice(w * 7, w * 7 + 7))
}

/** "December 2026". */
export const monthTitle = (year: number, month: number) =>
  new Date(year, month, 1).toLocaleDateString(LOCALE, { month: 'long', year: 'numeric' })

/** The year and month a picker opens on: the due date, else today. */
export function openOn(day: string | null, now = new Date()): { year: number; month: number } {
  const d = (day && parse(day)) || now
  return { year: d.getFullYear(), month: d.getMonth() }
}
