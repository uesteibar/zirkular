import { KIND } from '../../replica/reducer'
import { byRank, issueNumberKey, LIST_ORDER } from '../../replica/select'
import type { Issue, LogEvent, Status } from '../../replica/types'
import { dueOf, isClosed, isoDay } from '../../ui/dueDate'
import type { DailyGrouping } from './grouping'

/** Daily works on local calendar days, `YYYY-MM-DD`, the same as due dates. */
const DAYS_IN_WEEK = 7
const THURSDAY = 3
const WEEKDAY = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']
const MONTH = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
const WEEKDAY_LONG = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday']
export const MONTH_LONG = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December']
const BACK_FROM_DONE: Status = 'todo'

export const ALL_GROUP = 'all'

const toDate = (day: string) => new Date(Number(day.slice(0, 4)), Number(day.slice(5, 7)) - 1, Number(day.slice(8, 10)))

export function addDays(day: string, n: number): string {
  const d = toDate(day)
  d.setDate(d.getDate() + n)
  return isoDay(d)
}

const daysBetween = (from: string, to: string) => Math.round((toDate(to).getTime() - toDate(from).getTime()) / 86_400_000)

export const mondayOf = (day: string) => addDays(day, -((toDate(day).getDay() + 6) % DAYS_IN_WEEK))

export const weekOf = (day: string) => Array.from({ length: DAYS_IN_WEEK }, (_, k) => addDays(mondayOf(day), k))

export const nextMonday = (today: string) => addDays(mondayOf(today), DAYS_IN_WEEK)

/**
 * The month the week strip opens into: the month of the week's Thursday, in full weeks from the Monday
 * on or before its 1st. `row` is the week's row in it. `month` counts from 0.
 */
export type MonthView = { year: number; month: number; start: string; rows: number; row: number }

export function monthOfWeek(weekStart: string): MonthView {
  const thursday = toDate(addDays(mondayOf(weekStart), THURSDAY))
  const year = thursday.getFullYear()
  const month = thursday.getMonth()
  const start = mondayOf(isoDay(new Date(year, month, 1)))
  const last = isoDay(new Date(year, month + 1, 0))
  return {
    year,
    month,
    start,
    rows: daysBetween(start, mondayOf(last)) / DAYS_IN_WEEK + 1,
    row: daysBetween(start, mondayOf(weekStart)) / DAYS_IN_WEEK,
  }
}

/** The week a month arrow goes to: the one holding the 8th of the month `by` months away, always inside that month. */
export function shiftMonth(weekStart: string, by: number): string {
  const { year, month } = monthOfWeek(weekStart)
  return mondayOf(isoDay(new Date(year, month + by, 8)))
}

/** "Wed 23 Dec", with the year when it is not today's. */
export function shortDay(day: string, today: string): string {
  const d = toDate(day)
  const text = `${WEEKDAY[d.getDay()]} ${d.getDate()} ${MONTH[d.getMonth()]}`
  return day.slice(0, 4) === today.slice(0, 4) ? text : `${text} ${d.getFullYear()}`
}

/** "Wednesday, 23 December", with the year when it is not today's. */
export function longDay(day: string, today: string): string {
  const d = toDate(day)
  const text = `${WEEKDAY_LONG[d.getDay()]}, ${d.getDate()} ${MONTH_LONG[d.getMonth()]}`
  return day.slice(0, 4) === today.slice(0, 4) ? text : `${text} ${d.getFullYear()}`
}

/** The header's name for a day: Today, Tomorrow, Yesterday, else its date. */
export function dayTitle(day: string, today: string): string {
  if (day === today) return 'Today'
  if (day === addDays(today, 1)) return 'Tomorrow'
  if (day === addDays(today, -1)) return 'Yesterday'
  return shortDay(day, today)
}

const isOpen = (i: Issue) => !isClosed(i.status)
const dueDay = (i: Issue) => dueOf(i)?.day ?? null

/** `null` and absent come last, the rest ascending. */
const lastWithout = <T extends string | number>(a: T | null | undefined, b: T | null | undefined) => {
  if (a == null || b == null) return Number(a == null) - Number(b == null)
  return a === b ? 0 : a < b ? -1 : 1
}

/** The reader's due day ascending, an issue with none last. Inside a day, the ones with a time first, by its moment. */
const dueFirst = (a: Issue, b: Issue) => lastWithout(dueDay(a), dueDay(b)) || lastWithout(a.due_at, b.due_at)

const byPeriod = (a: Issue, b: Issue) => (a.occurrence_at !== undefined && b.occurrence_at !== undefined ? a.occurrence_at - b.occurrence_at : 0)

/** The key's prefix, then its number ascending, a key with no number last: ZIR-9 before ZIR-12. */
const byKey = (a: string, b: string) => {
  const prefixA = a.split('-')[0]
  const prefixB = b.split('-')[0]
  if (prefixA !== prefixB) return prefixA < prefixB ? -1 : 1
  const numberA = issueNumberKey(a)
  const numberB = issueNumberKey(b)
  if (Number.isNaN(numberA) || Number.isNaN(numberB)) return Number(Number.isNaN(numberA)) - Number(Number.isNaN(numberB))
  return numberA - numberB
}

/**
 * Daily's one row order, shared by every list in it: due day and time, then rank, then the project's place in `projectOrder`
 * (a project it misses last), then the period's time for copies of recurring issues, then the key. Equal ranks are
 * common across projects, and every upcoming copy has the same one, so the later keys decide the order.
 */
export function dailyOrder(projectOrder: string[]): (a: Issue, b: Issue) => number {
  const projectIndex = (i: Issue) => {
    const at = projectOrder.indexOf(i.project_id)
    return at === -1 ? projectOrder.length : at
  }
  return (a, b) => dueFirst(a, b) || byRank(a, b) || projectIndex(a) - projectIndex(b) || byPeriod(a, b) || byKey(a.key, b.key)
}

/** Due on a day before `today`. An issue whose time passed today is late, but its day is still today. */
const isEarlier = (i: Issue, today: string) => {
  const day = dueDay(i)
  return !!day && day < today
}

export type DayIssues = { overdue: Issue[]; open: Issue[]; done: Issue[] }

/** What a day lists: its own open and done issues, and on today also the open ones whose day has passed. Canceled never. */
export function dayIssues(issues: Issue[], day: string, today: string, projectOrder: string[]): DayIssues {
  const own = issues.filter((i) => dueDay(i) === day)
  const order = dailyOrder(projectOrder)
  return {
    overdue: day === today ? issues.filter((i) => isOpen(i) && isEarlier(i, today)).sort(order) : [],
    open: own.filter(isOpen).sort(order),
    done: own.filter((i) => i.status === 'done').sort(order),
  }
}

/** Each day's open work: the open issues due that day, and on today also the open overdue ones. Past days hold none. */
export function openWork(issues: Issue[], today: string): Map<string, number> {
  const work = new Map<string, number>()
  for (const i of issues) {
    const due = dueDay(i)
    if (!due || !isOpen(i)) continue
    const day = due < today ? today : due
    work.set(day, (work.get(day) ?? 0) + 1)
  }
  return work
}

/** A day's glass is full at this much open work. */
const GLASS_FULL = 10

/** How full a day's glass is, from 0 to 1, for its open work. */
export const glassLevel = (open: number) => Math.min(open, GLASS_FULL) / GLASS_FULL

export type DailyGroup = { id: string; issues: Issue[] }

/** The groups of a day's open issues, each in Daily's row order. Projects follow `projectOrder`; any it misses come last. */
export function groupDaily(issues: Issue[], by: DailyGrouping, projectOrder: string[]): DailyGroup[] {
  const sorted = [...issues].sort(dailyOrder(projectOrder))
  if (by === 'none') return [{ id: ALL_GROUP, issues: sorted }]
  const ids =
    by === 'status'
      ? LIST_ORDER.filter((s) => !isClosed(s))
      : [...projectOrder, ...new Set(sorted.map((i) => i.project_id).filter((p) => !projectOrder.includes(p)))]
  const of = (i: Issue): string => (by === 'status' ? i.status : i.project_id)
  return ids.map((id) => ({ id, issues: sorted.filter((i) => of(i) === id) })).filter((g) => g.issues.length > 0)
}

/** The status a click on a done issue's circle restores: the one it had before it was last marked done, else Todo. */
export function statusBeforeDone(history: LogEvent[] | undefined): Status {
  for (const e of [...(history ?? [])].reverse()) {
    const change = e.kind === KIND.issueUpdated ? (e.payload?.status as { from: Status; to: Status } | undefined) : undefined
    if (change?.to === 'done') return isClosed(change.from) ? BACK_FROM_DONE : change.from
  }
  return BACK_FROM_DONE
}
