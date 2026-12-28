import type { FilterField, Issue, IssueLink, ViewDisplay, ViewFilter } from '../replica/types'
import { LINK } from '../replica/relations'
import { dueOf, isOverdue, isoDay } from '../ui/dueDate'
import { addDays } from './daily/days'

/** What an issue holds that has no value of the field: no assignee, no epic, no label, no due date, no complexity. */
export const NONE = 'none'
/** The assignee that stands for whoever reads the page. */
export const ME = 'me'
export const DUE = { overdue: 'overdue', today: 'today', week: 'next_7_days' } as const
/** Today and the six days after it. */
const DAYS_AFTER_TODAY = 6

/** In the order the menu lists them. */
export const FILTER_FIELDS: readonly FilterField[] = ['status', 'assignee', 'epic', 'label', 'due', 'complexity']
export type FilterOp = ViewFilter['op']

/** Who reads the page, and when: "Me", "Today" and "Overdue" depend on it. */
export type Reader = { me: string; now: number }

/** Label names are one whatever the case of their ASCII letters. The mark keeps a label called "none" apart from no label. */
const labelValue = (name: string) => `#${name.replace(/[A-Z]/g, (c) => c.toLowerCase())}`

export const sameLabel = (a: string, b: string) => labelValue(a) === labelValue(b)

function dueValues(issue: Issue, now: number): string[] {
  const day = dueOf(issue)?.day
  if (!day) return [NONE]
  const at = new Date(now)
  const today = isoDay(at)
  const held: [string, boolean][] = [
    [DUE.overdue, isOverdue(issue, at)],
    [DUE.today, day === today],
    [DUE.week, day >= today && day <= addDays(today, DAYS_AFTER_TODAY)],
  ]
  return held.filter(([, holds]) => holds).map(([value]) => value)
}

/** The values of a field that hold for an issue. */
const VALUES: Record<FilterField, (issue: Issue, reader: Reader) => string[]> = {
  status: (i) => [i.status],
  assignee: (i, { me }) => (i.assignee_id === null ? [NONE] : i.assignee_id === me ? [i.assignee_id, ME] : [i.assignee_id]),
  epic: (i) => [i.epic_id ?? NONE],
  label: (i) => (i.labels.length ? i.labels.map(labelValue) : [NONE]),
  due: (i, { now }) => dueValues(i, now),
  complexity: (i) => [i.complexity ?? NONE],
}

function passes(issue: Issue, { field, op, values }: ViewFilter, reader: Reader): boolean {
  const held = VALUES[field](issue, reader)
  const any = values.some((v) => held.includes(field === 'label' && v !== NONE ? labelValue(v) : v))
  return any === (op === 'is')
}

/** Whether a filter asks for this status by name: its issues show whatever the Display switches say. */
export const asksFor = (filters: ViewFilter[], status: Issue['status']) =>
  filters.some((f) => f.field === 'status' && f.op === 'is' && f.values.includes(status))

type Narrowing = { filters: ViewFilter[] } & Pick<ViewDisplay, 'sub_issues'>

/**
 * Whether the filters and the "Show sub-issues" switch let an issue through: the one answer for a page's issues and
 * for the copies its recurring issues will make. Canceled issues pass, so that a page can say how many it hides.
 */
export function letsThrough({ filters, sub_issues }: Narrowing, links: IssueLink[], reader: Reader): (issue: Issue) => boolean {
  const subs = new Set(sub_issues ? [] : links.filter((l) => l.kind === LINK.parent).map((l) => l.from))
  return (issue) => !subs.has(issue.key) && filters.every((f) => passes(issue, f, reader))
}

/** Whether a view holds an issue: it lets it through, and does not hide it as canceled. */
export function inView(view: Narrowing & Pick<ViewDisplay, 'canceled'>, links: IssueLink[], reader: Reader): (issue: Issue) => boolean {
  const through = letsThrough(view, links, reader)
  const canceled = view.canceled || asksFor(view.filters, 'canceled')
  return (issue) => (canceled || issue.status !== 'canceled') && through(issue)
}

export const filterOf = (filters: ViewFilter[], field: FilterField) => filters.find((f) => f.field === field)
export const withoutField = (filters: ViewFilter[], field: FilterField) => filters.filter((f) => f.field !== field)
export const withOp = (filters: ViewFilter[], field: FilterField, op: FilterOp) => filters.map((f) => (f.field === field ? { ...f, op } : f))

/** Ticks a value, or unticks it: a filter goes with its last value. */
export function toggleValue(filters: ViewFilter[], field: FilterField, value: string): ViewFilter[] {
  const at = filterOf(filters, field)
  if (!at) return [...filters, { field, op: 'is', values: [value] }]
  const values = at.values.includes(value) ? at.values.filter((v) => v !== value) : [...at.values, value]
  return values.length ? filters.map((f) => (f === at ? { ...f, values } : f)) : withoutField(filters, field)
}

const sameValues = (a: string[], b: string[]) => a.length === b.length && a.every((v) => b.includes(v))

/** Two lists that let the same issues through, in whatever order they were put together. */
export const sameFilters = (a: ViewFilter[], b: ViewFilter[]) =>
  a.length === b.length &&
  a.every((f) => {
    const other = filterOf(b, f.field)
    return !!other && other.op === f.op && sameValues(f.values, other.values)
  })
