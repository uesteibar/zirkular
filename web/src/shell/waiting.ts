import { useEffect, useMemo } from 'react'
import { create } from 'zustand'
import { api, type Workspace, type WorkspaceWaiting } from '../api'
import { KIND } from '../replica/reducer'
import { onLogEvents } from '../replica/store'
import type { LogEvent } from '../replica/types'
import { refreshWorkspaces, useWorkspaces, workspaceNow } from './workspaces'

/** News comes in bursts: one read covers them. */
export const WAITING_REFETCH_MS = 300

/** What changes who is in which workspace, or what one is called. */
const WORKSPACE_KINDS = new Set<string>([
  KIND.workspaceUpdated,
  KIND.workspaceMemberAdded,
  KIND.workspaceMemberRemoved,
  KIND.workspaceRoleChanged,
  KIND.workspaceDeleted,
  KIND.workspaceRestored,
])

/** What can change the unread or the pending of a workspace, besides the kinds above. */
const NEWS_KINDS = new Set<string>([
  KIND.commentCreated,
  KIND.issueTextSettled,
  KIND.issueDeleted,
  KIND.issueRestored,
  KIND.inboxMarked,
  KIND.requestCreated,
  KIND.requestAnswered,
  KIND.requestResolved,
  KIND.requestReopened,
  KIND.projectDeleted,
  KIND.projectRestored,
  KIND.projectTransferred,
])

/** What waits for me in each workspace of mine, as the server last counted it. */
export const useWaiting = create<{ rows: WorkspaceWaiting[] }>(() => ({ rows: [] }))

/** Bumps on every read and on stop: only the newest answer counts. */
let generation = 0
let timer: ReturnType<typeof setTimeout> | undefined
let staleList = false
let running = false

async function read() {
  const gen = ++generation
  const list = staleList
  staleList = false
  try {
    if (list) await refreshWorkspaces()
    if (gen !== generation || useWorkspaces.getState().list.length < 2) return
    const rows = await api.waiting()
    if (gen === generation) useWaiting.setState({ rows })
  } catch {
    // The next news, or the next switch, reads again.
    staleList ||= list
  }
}

export function startWaiting() {
  running = true
  void read()
}

export function stopWaiting() {
  running = false
  generation++
  staleList = false
  clearTimeout(timer)
  useWaiting.setState({ rows: [] })
}

/** The log: whatever can change what waits in a workspace that is not on screen reads the counts again. */
export function waitingEvents(events: LogEvent[]) {
  if (!running) return
  const here = workspaceNow()?.slug
  const changed = events.some((e) => WORKSPACE_KINDS.has(e.kind))
  const news = useWorkspaces.getState().list.length > 1 && events.some((e) => NEWS_KINDS.has(e.kind) && e.workspace !== here)
  if (!changed && !news) return
  staleList ||= changed
  clearTimeout(timer)
  timer = setTimeout(() => void read(), WAITING_REFETCH_MS)
}

export type News = { workspace: Workspace; unread: number; pending: number; count: number }

/** The workspaces with something new for me that is not on screen. */
export function elsewhere(list: Workspace[], rows: WorkspaceWaiting[], open: string | null): News[] {
  return list.flatMap((workspace) => {
    const row = rows.find((r) => r.slug === workspace.slug)
    if (!row || workspace.id === open) return []
    const { unread, pending } = row
    return unread + pending ? [{ workspace, unread, pending, count: unread + pending }] : []
  })
}

export function useElsewhere(): News[] {
  const { list, open } = useWorkspaces()
  const rows = useWaiting((s) => s.rows)
  return useMemo(() => elsewhere(list, rows, open), [list, rows, open])
}

/** Keeps the counts read while someone is signed in, and reads them again on a switch: the one left may have some. */
export function useWaitingFeed() {
  const open = useWorkspaces((s) => s.open)
  useEffect(() => {
    if (open) startWaiting()
  }, [open])
  useEffect(() => {
    const off = onLogEvents((_, all) => waitingEvents(all))
    return () => {
      off()
      stopWaiting()
    }
  }, [])
}
