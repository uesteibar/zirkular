import { create } from 'zustand'
import { useReplica } from '../replica/store'
import { useUi } from '../ui/state'
import type { Issue, IssueLink } from '../replica/types'
import { LINK } from '../replica/relations'

/** The value that selects issues with no assignee, or with no epic. */
export const NONE = 'none'

export const FILTER_KINDS = ['epic', 'assignee', 'label'] as const
export type FilterKind = (typeof FILTER_KINDS)[number]
export type IssueFilters = Record<FilterKind, string[]>

export const NO_FILTERS: IssueFilters = { epic: [], assignee: [], label: [] }

export const hasFilters = (f: IssueFilters) => FILTER_KINDS.some((k) => f[k].length > 0)

/** An issue passes when, for every kind with a selection, it has any of the selected values. */
export function matches(issue: Issue, f: IssueFilters): boolean {
  if (f.epic.length && !f.epic.includes(issue.epic_id ?? NONE)) return false
  if (f.assignee.length && !f.assignee.includes(issue.assignee_id ?? NONE)) return false
  if (f.label.length && !issue.labels.some((l) => f.label.includes(l))) return false
  return true
}

export const applyFilters = (issues: Issue[], f: IssueFilters) => (hasFilters(f) ? issues.filter((i) => matches(i, f)) : issues)

/** The issues that are no one's sub-issue. Filters never bring a sub-issue back. */
export function withoutSubIssues(issues: Issue[], links: IssueLink[]): Issue[] {
  const subs = new Set(links.filter((l) => l.kind === LINK.parent).map((l) => l.from))
  return subs.size ? issues.filter((i) => !subs.has(i.key)) : issues
}

/** Applies the Display setting "Show sub-issues" to the issues of a project, epic or all-projects page. */
export function usePageSubIssues(): (issues: Issue[]) => Issue[] {
  const show = useUi((s) => s.showSubIssues)
  const links = useReplica((s) => s.view.links)
  return (issues) => (show ? issues : withoutSubIssues(issues, links))
}

export const toggled = (f: IssueFilters, kind: FilterKind, value: string): IssueFilters => ({
  ...f,
  [kind]: f[kind].includes(value) ? f[kind].filter((v) => v !== value) : [...f[kind], value],
})

type FilterStore = {
  /** The selection of each project page; it lives for the visit, and an epic page shares its project's. */
  byProject: Record<string, IssueFilters>
  toggle: (projectId: string, kind: FilterKind, value: string) => void
  clear: (projectId: string) => void
}

export const useFilters = create<FilterStore>((set) => ({
  byProject: {},
  toggle: (projectId, kind, value) =>
    set((s) => ({ byProject: { ...s.byProject, [projectId]: toggled(s.byProject[projectId] ?? NO_FILTERS, kind, value) } })),
  clear: (projectId) => set((s) => ({ byProject: { ...s.byProject, [projectId]: NO_FILTERS } })),
}))
