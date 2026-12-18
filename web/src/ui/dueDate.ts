import type { Status } from '../replica/types'

/** A due date is a calendar day, `YYYY-MM-DD`, with no time and no zone: these read it as the reader's local day. */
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

/** "Dec 20", and "Dec 20, 2027" when the year is not the current one. */
export function dueLabel(day: string, now = new Date()): string {
  const d = parse(day)
  if (!d) return day
  const text = d.toLocaleDateString(LOCALE, { month: 'short', day: 'numeric' })
  return d.getFullYear() === now.getFullYear() ? text : `${text}, ${d.getFullYear()}`
}

/** The full day for a tooltip: "Sunday, December 20, 2026". */
export function dueLong(day: string): string {
  return parse(day)?.toLocaleDateString(LOCALE, { weekday: 'long', year: 'numeric', month: 'long', day: 'numeric' }) ?? day
}

const CLOSED: Status[] = ['done', 'canceled']

/** Past its day and still open. A closed issue is never overdue; the day itself is not late yet. */
export function isOverdue(day: string | null, status: Status, now = new Date()): boolean {
  return !!day && !CLOSED.includes(status) && day < isoDay(now)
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
