import type { Segment } from '../shell/inboxNav'
import { useSyncExternalStore } from 'react'
import { create } from 'zustand'
import type { Lane } from '../replica/move'
import type { Status } from '../replica/types'
import { ALL_GROUPINGS, GROUPINGS, type Grouping } from '../views/board/lanes'
import { parseSidebarWidth, SIDEBAR_DEFAULT_WIDTH, type SidebarShape } from '../shell/sidebarWidth'
import { DAILY_GROUPINGS, type DailyGrouping } from '../views/daily/grouping'

export const MOBILE_MAX_WIDTH = 760
export const isMobile = () => window.innerWidth <= MOBILE_MAX_WIDTH

/** Whether motion should be left out: every change is then instant. */
export const reducedMotion = () => window.matchMedia('(prefers-reduced-motion: reduce)').matches

const PHONE_QUERY = `(max-width: ${MOBILE_MAX_WIDTH}px)`
const subscribePhone = (notify: () => void) => {
  const q = window.matchMedia(PHONE_QUERY)
  q.addEventListener('change', notify)
  return () => q.removeEventListener('change', notify)
}
/** True on a phone-sized window, and follows it when the window is resized. */
export const usePhone = () => useSyncExternalStore(subscribePhone, isMobile)

export const TL_ORDER_KEY = 'zk-tl'
export type TimelineOrder = 'newest' | 'oldest'

/** The layout each page shows is kept under `zk-layout:<page>`. The bare key held one layout for every page: it is now the default of a page with none of its own. */
export const LAYOUT_KEY = 'zk-layout'
/** How Daily groups a day, per page like the layout. */
export const DAILY_GROUP_KEY = 'zk-daily-group'
/** The pages that keep a layout: My issues, All projects, and each project by its id (its epic tabs share it). */
export const MY_PAGE = 'my'
export const ALL_PAGE = 'all'
/** Whether project, epic and all-projects pages list sub-issues: one setting for every page. */
export const SUBS_KEY = 'zk-subs'
const SUBS_OFF = '0'
export const GROUP_KEY = 'zk-group'
export const GROUP_ALL_KEY = 'zk-group-all'
export type Layout = 'list' | 'board' | 'daily'
const EVERY_LAYOUT: Layout[] = ['list', 'board', 'daily']
const MY_LAYOUTS: Layout[] = ['list', 'daily']

/** The sidebar's last expanded width, and whether it is folded to the icon rail. */
export const SIDEBAR_WIDTH_KEY = 'zk-side-w'
export const SIDEBAR_RAIL_KEY = 'zk-side-rail'
const RAIL_ON = '1'

/** Sidebar sections the user folded, by section id. */
export const SECTIONS_CLOSED_KEY = 'zk-sections-closed'
function storedClosedSections(): Record<string, boolean> {
  try {
    const v: unknown = JSON.parse(stored(SECTIONS_CLOSED_KEY, '{}'))
    return v && typeof v === 'object' ? (v as Record<string, boolean>) : {}
  } catch {
    return {}
  }
}

export function stored(key: string, fallback: string) {
  try {
    return localStorage.getItem(key) ?? fallback
  } catch {
    return fallback
  }
}
/** The layouts a page offers: My issues has no Board. */
export const pageLayouts = (page: string) => (page === MY_PAGE ? MY_LAYOUTS : EVERY_LAYOUT)

const pageKey = (key: string, page: string) => `${key}:${page}`

function storedLayout(page: string): Layout {
  const offered = pageLayouts(page)
  const pick = (v: string) => offered.find((l) => l === v)
  return pick(stored(pageKey(LAYOUT_KEY, page), '')) ?? pick(stored(LAYOUT_KEY, '')) ?? (page === MY_PAGE ? 'list' : 'board')
}

const PROJECT_PAGE_GROUPINGS = DAILY_GROUPINGS.filter((g) => g !== 'project')
/** A project page (or one of its epic tabs): every issue on it is in that one project. */
export const isProjectPage = (page: string) => page !== MY_PAGE && page !== ALL_PAGE
/** The Daily groupings a page offers, the default first. A project page has no Project grouping. */
export const dailyGroupings = (page: string): readonly DailyGrouping[] =>
  isProjectPage(page) ? PROJECT_PAGE_GROUPINGS : DAILY_GROUPINGS

function storedDailyGroup(page: string): DailyGrouping {
  const offered = dailyGroupings(page)
  return offered.find((g) => g === stored(pageKey(DAILY_GROUP_KEY, page), '')) ?? offered[0]!
}

export function remember(key: string, value: string) {
  try {
    localStorage.setItem(key, value)
  } catch {
    // Private mode: the choice lasts for this visit only.
  }
}

export type IssuePick = { project: string; assignee: string }

type UiState = {
  /** Layouts chosen in this visit, by page; a page not here reads its stored value (`layoutOf`). */
  layouts: Record<string, Layout>
  setLayout: (page: string, layout: Layout) => void
  /** Daily groupings chosen in this visit, by page, read through `dailyGroupOf`. */
  dailyGroups: Record<string, DailyGrouping>
  setDailyGroup: (page: string, by: DailyGrouping) => void
  /** The day Daily shows while it is on screen: a new issue is due that day. */
  dailyDay: string | null
  setDailyDay: (day: string | null) => void
  /** Opens My issues in Daily, on today: the finder's "Go to Daily". The caller navigates there. */
  showDaily: () => void
  /** Counts those requests, so that a Daily already on screen goes back to today. */
  todayAsked: number
  /** How the board is split into lanes. */
  groupBy: Grouping
  setGroupBy: (by: Grouping) => void
  /** The same for the all-projects page, where the rows start as projects. */
  groupByAll: Grouping
  setGroupByAll: (by: Grouping) => void
  /** Project, epic and all-projects pages list sub-issues as their own rows and cards. */
  showSubIssues: boolean
  toggleSubIssues: () => void
  /** Done starts collapsed; these are the scopes where it was opened. */
  doneOpen: Record<string, boolean>
  toggleDone: (key: string) => void
  /** Canceled issues are hidden until asked for, per page like Done. */
  canceledOpen: Record<string, boolean>
  toggleCanceled: (key: string) => void
  laneClosed: Record<string, boolean>
  toggleLane: (key: string) => void
  /** The new-issue dialog, with the status the opener asked for, and the day Daily showed. */
  /** `repeat` opens the dialog with its Repeat picker open: a new recurring issue. */
  newIssue: { status?: Status; project?: string; due?: string; repeat?: boolean; pick?: IssuePick; lane?: Lane } | null
  /** `lane` is the epic or the assignee of the lane its `+` is in. */
  openNewIssue: (status?: Status, project?: string, lane?: Lane) => void
  /** A new issue for this assignee in this project, whatever a kept draft picked. */
  openIssueFor: (pick: IssuePick) => void
  openNewRecurring: (project: string) => void
  closeNewIssue: () => void
  /** The new-project dialog. */
  newProject: boolean
  setNewProject: (open: boolean) => void
  /** The project the delete confirm is asking about. */
  confirmDelete: string | null
  setConfirmDelete: (id: string | null) => void
  /** The project whose sidebar row is being renamed. */
  renaming: string | null
  setRenaming: (id: string | null) => void
  /** The key of an issue to flash once it shows. */
  flash: string | null
  setFlash: (key: string | null) => void
  /** One order for the activity of every issue. */
  tlOrder: TimelineOrder
  toggleTlOrder: () => void
  /** The sidebar's width when open, and whether it is the icon rail. */
  sideWidth: number
  sideRail: boolean
  /** Set while its edge is dragged (no animation) and for the moment after a snap (animated). */
  sideDragging: boolean
  sideSnapping: boolean
  /** A shape from a drag is kept for the visit only; `remember` stores it. */
  setSide: (shape: SidebarShape, remember?: boolean) => void
  toggleSideRail: () => void
  resetSide: () => void
  setSideDragging: (dragging: boolean) => void
  setSideSnapping: (snapping: boolean) => void
  /** Sidebar sections folded by the user ("projects", "workspace"). */
  sectionsClosed: Record<string, boolean>
  toggleSection: (id: string) => void
  answeredOpen: boolean
  /** The segment of the Inbox shown last in this visit: where the sidebar and the tab bar open it. */
  inboxSegment: Segment
  setInboxSegment: (segment: Segment) => void
  toggleAnswered: () => void
  palette: boolean
  setPalette: (open: boolean) => void
  connect: boolean
  setConnect: (open: boolean) => void
  shortcuts: boolean
  setShortcuts: (open: boolean) => void
  invite: boolean
  setInvite: (open: boolean) => void
  /** The new-workspace dialog. */
  newWorkspace: boolean
  setNewWorkspace: (open: boolean) => void
  /** A project on its way to another workspace, waiting for a yes. `to` is that workspace's id. */
  transfer: { project: string; to: string } | null
  setTransfer: (transfer: { project: string; to: string } | null) => void
  /** An issue with sub-issues on its way to another project, while the person is asked. */
  moving: { key: string; project: string } | null
  setMoving: (moving: { key: string; project: string } | null) => void
}

export const useUi = create<UiState>((set, get) => ({
  layouts: {},
  setLayout(page, layout) {
    if (!pageLayouts(page).includes(layout)) return
    remember(pageKey(LAYOUT_KEY, page), layout)
    set((s) => ({ layouts: { ...s.layouts, [page]: layout } }))
  },
  dailyGroups: {},
  setDailyGroup(page, by) {
    if (!dailyGroupings(page).includes(by)) return
    remember(pageKey(DAILY_GROUP_KEY, page), by)
    set((s) => ({ dailyGroups: { ...s.dailyGroups, [page]: by } }))
  },
  dailyDay: null,
  setDailyDay: (dailyDay) => set({ dailyDay }),
  showDaily() {
    get().setLayout(MY_PAGE, 'daily')
    set((s) => ({ todayAsked: s.todayAsked + 1 }))
  },
  todayAsked: 0,
  groupBy: ((g) => (GROUPINGS.find((x) => x === g) ?? 'none'))(stored(GROUP_KEY, 'none')),
  setGroupBy(groupBy) {
    remember(GROUP_KEY, groupBy)
    set({ groupBy })
  },
  groupByAll: ((g) => (ALL_GROUPINGS.find((x) => x === g) ?? 'project'))(stored(GROUP_ALL_KEY, 'project')),
  setGroupByAll(groupByAll) {
    remember(GROUP_ALL_KEY, groupByAll)
    set({ groupByAll })
  },
  showSubIssues: stored(SUBS_KEY, '') !== SUBS_OFF,
  toggleSubIssues() {
    const showSubIssues = !get().showSubIssues
    remember(SUBS_KEY, showSubIssues ? '1' : SUBS_OFF)
    set({ showSubIssues })
  },
  doneOpen: {},
  toggleDone: (key) => set((s) => ({ doneOpen: { ...s.doneOpen, [key]: !s.doneOpen[key] } })),
  canceledOpen: {},
  toggleCanceled: (key) => set((s) => ({ canceledOpen: { ...s.canceledOpen, [key]: !s.canceledOpen[key] } })),
  laneClosed: {},
  toggleLane: (key) => set((s) => ({ laneClosed: { ...s.laneClosed, [key]: !s.laneClosed[key] } })),
  newIssue: null,
  openNewIssue: (status, project, lane) => set({ newIssue: { status, project, lane, due: get().dailyDay ?? undefined }, palette: false }),
  openIssueFor: (pick) => set({ newIssue: { pick, due: get().dailyDay ?? undefined }, palette: false }),
  openNewRecurring: (project) => set({ newIssue: { project, repeat: true }, palette: false }),
  closeNewIssue: () => set({ newIssue: null }),
  newProject: false,
  setNewProject: (newProject) => set({ newProject, palette: false }),
  confirmDelete: null,
  setConfirmDelete: (confirmDelete) => set({ confirmDelete }),
  renaming: null,
  setRenaming: (renaming) => set({ renaming }),
  flash: null,
  setFlash: (flash) => set({ flash }),
  tlOrder: stored(TL_ORDER_KEY, 'newest') === 'oldest' ? 'oldest' : 'newest',
  toggleTlOrder() {
    const tlOrder = get().tlOrder === 'newest' ? 'oldest' : 'newest'
    remember(TL_ORDER_KEY, tlOrder)
    set({ tlOrder })
  },
  sectionsClosed: storedClosedSections(),
  toggleSection: (id) =>
    set((s) => {
      const sectionsClosed = { ...s.sectionsClosed, [id]: !s.sectionsClosed[id] }
      remember(SECTIONS_CLOSED_KEY, JSON.stringify(sectionsClosed))
      return { sectionsClosed }
    }),
  sideWidth: parseSidebarWidth(stored(SIDEBAR_WIDTH_KEY, '')),
  sideRail: stored(SIDEBAR_RAIL_KEY, '') === RAIL_ON,
  sideDragging: false,
  sideSnapping: false,
  setSide(shape, keep = true) {
    if (keep) {
      remember(SIDEBAR_WIDTH_KEY, String(shape.width))
      remember(SIDEBAR_RAIL_KEY, shape.rail ? RAIL_ON : '')
    }
    set({ sideWidth: shape.width, sideRail: shape.rail })
  },
  toggleSideRail: () => get().setSide({ rail: !get().sideRail, width: get().sideWidth }),
  resetSide: () => get().setSide({ rail: false, width: SIDEBAR_DEFAULT_WIDTH }),
  setSideDragging: (sideDragging) => set({ sideDragging }),
  setSideSnapping: (sideSnapping) => set({ sideSnapping }),
  answeredOpen: false,
  inboxSegment: 'decisions',
  setInboxSegment: (inboxSegment) => set({ inboxSegment }),
  toggleAnswered: () => set((s) => ({ answeredOpen: !s.answeredOpen })),
  palette: false,
  setPalette: (palette) => set({ palette }),
  connect: false,
  setConnect: (connect) => set({ connect }),
  shortcuts: false,
  setShortcuts: (shortcuts) => set({ shortcuts }),
  invite: false,
  setInvite: (invite) => set({ invite }),
  newWorkspace: false,
  setNewWorkspace: (newWorkspace) => set({ newWorkspace }),
  transfer: null,
  setTransfer: (transfer) => set({ transfer }),
  moving: null,
  setMoving: (moving) => set({ moving }),
}))

/** The layout a page shows: chosen in this visit, else stored for it, else the old shared value, else its default. */
export const layoutOf = (page: string) => useUi.getState().layouts[page] ?? storedLayout(page)
export const useLayout = (page: string) => useUi((s) => s.layouts[page] ?? storedLayout(page))

/** How Daily groups a page: chosen, else stored, else Project on My issues and All projects and Status on a project. */
export const dailyGroupOf = (page: string) => useUi.getState().dailyGroups[page] ?? storedDailyGroup(page)
export const useDailyGroup = (page: string) => useUi((s) => s.dailyGroups[page] ?? storedDailyGroup(page))
