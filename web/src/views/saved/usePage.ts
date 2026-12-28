import { useShallow } from 'zustand/react/shallow'
import { useReplica } from '../../replica/store'
import type { Issue, ViewFilter } from '../../replica/types'
import { useSession } from '../../session'
import { ALL_PAGE, useUi } from '../../ui/state'
import { useNow } from '../../ui/time'
import { asksFor, inView, letsThrough } from '../filters'
import type { DisplaySettings } from './device'
import type { FilterTarget } from './filterMenu'
import { changeDisplay, displayOf, filtersOf, foldDone, setFilters, useViews, type PageRef } from './page'

/** How a page lists its issues, from its view or from this device, and what changes it. */
export type PageDisplay = {
  /** Where folded lanes are kept: the view, else the page. */
  scope: string
  settings: DisplaySettings
  change: (to: Partial<DisplaySettings>) => void
  doneOpen: boolean
  /** Absent while a filter asks for Done: its group is open. */
  toggleDone?: () => void
  /** A filter asks for Done by name. */
  doneAsked: boolean
  canceledOpen: boolean
  /** Absent while a filter asks for Canceled. */
  toggleCanceled?: () => void
}

export type Page = {
  filters: ViewFilter[]
  display: PageDisplay
  /** What the page lists of some issues, the canceled ones it hides too: real ones, or the copies recurring issues will make. */
  narrow: (issues: Issue[]) => Issue[]
  /** Whether the page shows an issue. */
  holds: (issue: Issue) => boolean
}

/** Folding Done in a view is yours, and leaves its switch alone. Elsewhere the header and the switch are one setting. */
function doneOf(page: PageRef, settings: DisplaySettings, asked: boolean) {
  const { viewId } = page
  if (asked) return { doneAsked: true, doneOpen: true }
  const open = (viewId ? useViews.getState().doneFolds[viewId] : undefined) ?? settings.done
  return { doneAsked: false, doneOpen: open, toggleDone: () => (viewId ? foldDone(viewId, !open) : changeDisplay(page, { done: !open })) }
}

function displayFor(page: PageRef, filters: ViewFilter[]): PageDisplay {
  const settings = displayOf(page)
  const canceledAsked = asksFor(filters, 'canceled')
  return {
    scope: page.viewId ?? page.projectId,
    settings,
    change: (to) => changeDisplay(page, to),
    ...doneOf(page, settings, asksFor(filters, 'done')),
    canceledOpen: settings.canceled || canceledAsked,
    toggleCanceled: canceledAsked ? undefined : () => changeDisplay(page, { canceled: !settings.canceled }),
  }
}

/** Renders the caller again when anything the page's filters or display come from changes. */
function useSources() {
  useViews()
  useReplica((s) => s.view.views)
  useUi(useShallow((s) => [s.layouts, s.dailyGroups, s.groupBy, s.groupByAll, s.showSubIssues, s.doneOpen, s.canceledOpen]))
}

/** What a page that lists issues shows, and how. */
export function usePage(page: PageRef): Page {
  useSources()
  const links = useReplica((s) => s.view.links)
  const me = useSession((s) => s.member!.id)
  const reader = { me, now: useNow() }
  const filters = filtersOf(page)
  const display = displayFor(page, filters)
  const through = letsThrough({ filters, sub_issues: display.settings.sub_issues }, links, reader)
  return {
    filters,
    display,
    narrow: (issues) => issues.filter(through),
    holds: inView({ filters, sub_issues: display.settings.sub_issues, canceled: display.settings.canceled }, links, reader),
  }
}

/** The filters of a page, for the menus and chips that change them. */
export const targetOf = (page: PageRef): FilterTarget => ({
  sig: `${page.projectId}-${page.viewId ?? ''}`,
  projectId: page.projectId === ALL_PAGE ? undefined : page.projectId,
  get: () => filtersOf(page),
  set: (filters) => setFilters(page, filters),
})
