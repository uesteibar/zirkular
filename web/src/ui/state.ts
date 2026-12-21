import { useSyncExternalStore } from 'react'
import { create } from 'zustand'
import type { Status } from '../replica/types'
import { ALL_GROUPINGS, GROUPINGS, type Grouping } from '../views/board/lanes'
import { parseSidebarWidth, SIDEBAR_DEFAULT_WIDTH, type SidebarShape } from '../shell/sidebarWidth'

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

export const LAYOUT_KEY = 'zk-layout'
/** Whether project, epic and all-projects pages list sub-issues: one setting for every page. */
export const SUBS_KEY = 'zk-subs'
const SUBS_OFF = '0'
export const GROUP_KEY = 'zk-group'
export const GROUP_ALL_KEY = 'zk-group-all'
export type Layout = 'list' | 'board'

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

function stored(key: string, fallback: string) {
  try {
    return localStorage.getItem(key) ?? fallback
  } catch {
    return fallback
  }
}
function remember(key: string, value: string) {
  try {
    localStorage.setItem(key, value)
  } catch {
    // Private mode: the choice lasts for this visit only.
  }
}

type UiState = {
  /** The project page shows a board or a list. */
  layout: Layout
  setLayout: (layout: Layout) => void
  toggleLayout: () => void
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
  /** The new-issue dialog, with the status the opener asked for. */
  newIssue: { status?: Status; project?: string } | null
  openNewIssue: (status?: Status, project?: string) => void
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
  toggleAnswered: () => void
  palette: boolean
  setPalette: (open: boolean) => void
  connect: boolean
  setConnect: (open: boolean) => void
  invite: boolean
  setInvite: (open: boolean) => void
}

export const useUi = create<UiState>((set, get) => ({
  layout: stored(LAYOUT_KEY, 'board') === 'list' ? 'list' : 'board',
  setLayout(layout) {
    remember(LAYOUT_KEY, layout)
    set({ layout })
  },
  toggleLayout: () => get().setLayout(get().layout === 'board' ? 'list' : 'board'),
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
  openNewIssue: (status, project) => set({ newIssue: { status, project }, palette: false }),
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
  toggleAnswered: () => set((s) => ({ answeredOpen: !s.answeredOpen })),
  palette: false,
  setPalette: (palette) => set({ palette }),
  connect: false,
  setConnect: (connect) => set({ connect }),
  invite: false,
  setInvite: (invite) => set({ invite }),
}))
