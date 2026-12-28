import { create } from 'zustand'
import { api, type Workspace } from '../api'
import { remember, stored } from '../ui/state'
import { setCurrentWorkspace } from './workspace'

/** The workspace opened last on this device: where an address without one goes. */
const LAST_WORKSPACE_KEY = 'zk-workspace'

type WorkspacesStore = {
  /** Mine, oldest first. */
  list: Workspace[]
  /** The id of the one on screen: an id outlives a new slug. */
  open: string | null
  /** Slugs that a workspace of mine had while this page was open, and its id: an address made before still leads there. */
  former: Record<string, string>
}

export const useWorkspaces = create<WorkspacesStore>(() => ({ list: [], open: null, former: {} }))

const { getState: get, setState: set } = useWorkspaces

export const lastWorkspace = () => stored(LAST_WORKSPACE_KEY, '') || null

function takeSlug(slug: string) {
  setCurrentWorkspace(slug)
  remember(LAST_WORKSPACE_KEY, slug)
}

export function setWorkspaces(list: Workspace[]) {
  const { list: had, open, former } = get()
  const slugOf = new Map(list.map((w) => [w.id, w.slug]))
  const renamed = had.filter((w) => slugOf.has(w.id) && slugOf.get(w.id) !== w.slug).map((w) => [w.slug, w.id])
  const now = list.find((w) => w.id === open)
  if (now) takeSlug(now.slug)
  set({ list, former: { ...former, ...Object.fromEntries(renamed) } })
}

/** One workspace as the server just answered it: a new one, or one that changed. */
export function putWorkspace(w: Workspace) {
  const { list } = get()
  setWorkspaces(list.some((x) => x.id === w.id) ? list.map((x) => (x.id === w.id ? w : x)) : [...list, w])
}

export function dropWorkspace(slug: string) {
  setWorkspaces(get().list.filter((w) => w.slug !== slug))
}

export async function refreshWorkspaces() {
  setWorkspaces(await api.workspaces())
}

export function openWorkspace(w: Workspace) {
  takeSlug(w.slug)
  set({ open: w.id })
}

export function closeWorkspace() {
  setCurrentWorkspace('')
  set({ open: null })
}

/** Signed out: none of them is anyone's. */
export function forgetWorkspaces() {
  closeWorkspace()
  set({ list: [], former: {} })
}

/** The slug that `slug` leads to: itself, or the new one of a workspace that had it. */
export function slugNow(slug: string): string {
  const { list, former } = get()
  if (list.some((w) => w.slug === slug)) return slug
  return list.find((w) => w.id === former[slug])?.slug ?? slug
}

/** What names a workspace for good, by any slug it had: its id. The slug itself when it is none of mine. */
export const lastingName = (slug: string): string => get().list.find((w) => w.slug === slugNow(slug))?.id ?? slug

/** They stand in the bar, above a phone's width, when there is one to go to. */
export const inBar = (list: readonly Workspace[]) => list.length > 1

/** The bar has room for so many; the others are behind its last button. */
const BAR_ROOM = 5

/** The ones that the bar shows: the first of the list, and always `here`, which takes the last place when it is further down. */
export function shownInBar(list: Workspace[], here: string): Workspace[] {
  const first = list.slice(0, BAR_ROOM)
  const open = list.find((w) => w.id === here)
  return !open || first.includes(open) ? first : [...first.slice(0, -1), open]
}

const openOf = (s: WorkspacesStore) => s.list.find((w) => w.id === s.open)

/** The workspace on screen. */
export const useWorkspace = () => useWorkspaces(openOf)
export const workspaceNow = () => openOf(get())
