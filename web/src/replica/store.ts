import { create } from 'zustand'
import { api, ApiError, type Written } from '../api'
import { currentWorkspace, inWorkspace } from '../shell/workspace'
import { refreshWorkspaces, useWorkspaces } from '../shell/workspaces'
import { showToast } from '../ui/toast'
import { BUILD_ID, clearCache, loadCache, saveCache } from './idb'
import { retire, uncovered, type Overlay } from './covered'
import { applyEvent, applyEvents, fromSnapshot, isKnownKind, KIND, LOCAL_SEQ, mergeHistory } from './reducer'
import { routeEvents, type Place, type Routed } from './route'
import { onStandingChange, standingEvents, standingHandler } from './standing'
import { followLog } from './sync'
import { EMPTY_REPLICA, type LogEvent, type Replica } from './types'

const SAVE_DEBOUNCE_MS = 400
/** A confirmed write waits for the log to reach it; past this the local copy is dropped anyway. */
const CONFIRM_TIMEOUT_MS = 8_000
/** Between two tries to read the snapshot again. */
const RELOAD_RETRY_MS = 5_000

type ReplicaStore = {
  phase: 'cold' | 'loading' | 'ready' | 'failed'
  /** What the server has told us, in log order. */
  base: Replica
  /** `base` with the writes still in flight on top: what the screen shows. */
  view: Replica
  overlays: Overlay[]
  /** Whether the sync stream is connected. */
  live: boolean
  /** Whether what the server had on connect is in: until then an unknown id may just not be here yet. */
  caughtUp: boolean
  error: string | null
}

export const useReplica = create<ReplicaStore>(() => ({
  phase: 'cold',
  base: EMPTY_REPLICA,
  view: EMPTY_REPLICA,
  overlays: [],
  live: false,
  caughtUp: false,
  error: null,
}))

/** Request events carry the request's id; a write in flight on one makes what the screen shows a guess. */
const REQUEST_KINDS = new Set<string>([KIND.requestCreated, KIND.requestAnswered, KIND.requestReopened, KIND.requestResolved])

/**
 * A request as the log holds it, or undefined while a write on it is on its way: what its
 * agent reads. The screen's copy may lack what the server fills in (labels, `changed`).
 */
export function settledRequest(s: Pick<ReplicaStore, 'base' | 'overlays'>, id: string) {
  const writing = s.overlays.some((o) => o.events.some((e) => REQUEST_KINDS.has(e.kind) && e.payload?.id === id))
  return writing ? undefined : s.base.requests[id]
}

const get = useReplica.getState
const set = useReplica.setState

const project = (base: Replica, overlays: Overlay[]) =>
  uncovered(base, overlays).reduce(applyEvent, standingEvents().reduce(applyEvent, base))

onStandingChange(() => set({ view: project(get().base, get().overlays) }))

function setBase(base: Replica) {
  const overlays = settle(base, get().overlays)
  set({ base, overlays, view: project(base, overlays) })
  scheduleSave()
}

/** Drop writes the log has caught up with. */
function settle(base: Replica, overlays: Overlay[]) {
  return overlays.filter((o) => o.confirmedSeq !== null && o.confirmedSeq <= base.seq).reduce(retire, overlays)
}

/** `mine` is what the workspace on screen takes of a batch; `all` is the batch, with what happened in the others. */
type LogFollower = (mine: LogEvent[], all: LogEvent[]) => void
const followers = new Set<LogFollower>()

/** Follow the log's events beside the replica, for what it does not hold (the Inbox's rows). */
export function onLogEvents(follower: LogFollower): () => void {
  followers.add(follower)
  return () => void followers.delete(follower)
}

/** Events from the log: they move the confirmed state and settle the writes they cover. */
export function receiveEvents(events: LogEvent[]) {
  const { events: mine, reload } = routed(events)
  if (mine.some((e) => !isKnownKind(e.kind))) skippedEvent = true
  sinceReload?.push(...mine)
  const base = applyEvents(get().base, mine)
  // Past the events of the other workspaces too: the stream carries them all, and resumes after this.
  setBase({ ...base, seq: events.reduce((seq, e) => Math.max(seq, e.seq), base.seq) })
  for (const follow of followers) follow(mine, events)
  if (reload) void reloadSnapshot()
}

let owner = ''
/** The id of the workspace the replica holds. Empty while none is open. */
let workspace = ''
/** Bumps when a workspace opens or closes: an answer asked for before must not land in the next one. */
let run = 0
let stopSync: (() => void) | null = null
let saveTimer: ReturnType<typeof setTimeout> | undefined
/** An event this bundle cannot reduce went by: the cursor is past it, so nothing from here may be cached. */
let skippedEvent = false
/** While the snapshot is read again: the events that came since. The snapshot may not have them. */
let sinceReload: LogEvent[] | null = null
let reloadTimer: ReturnType<typeof setTimeout> | undefined

/** The id of the workspace the replica holds. */
export const replicaWorkspace = () => workspace

function routed(events: LogEvent[]): Routed {
  if (!workspace) return { events, reload: false }
  const { list } = useWorkspaces.getState()
  const here = list.find((w) => w.id === workspace)
  // No longer in it: the frame is on its way out.
  if (!here) return { events: [], reload: false }
  const place: Place = { id: here.id, slug: here.slug, mine: list.map((w) => w.slug), me: owner }
  return routeEvents(events.filter((e) => e.seq > get().base.seq), place, get().base.members)
}

/**
 * Something happened here that the log does not tell in full: someone new, a project that came in. The screen keeps what
 * it has until the snapshot is in. The list of workspaces is read first, because one of them may have a new slug.
 */
async function reloadSnapshot() {
  const mine = run
  clearTimeout(reloadTimer)
  const since: LogEvent[] = (sinceReload = [])
  try {
    await refreshWorkspaces()
    if (mine !== run || since !== sinceReload) return
    const snapshot = await api.snapshot()
    if (mine !== run || since !== sinceReload) return
    const before = get().base
    sinceReload = null
    setBase(applyEvents({ ...fromSnapshot(snapshot), history: before.history }, since))
    // The log will not bring what the snapshot is already past, and a snapshot has no history.
    if (snapshot.seq > before.seq) for (const { key } of shownHistories) void loadHistory(key)
  } catch {
    if (mine === run && since === sinceReload) reloadTimer = setTimeout(() => void reloadSnapshot(), RELOAD_RETRY_MS)
  }
}

function scheduleSave() {
  clearTimeout(saveTimer)
  saveTimer = setTimeout(save, SAVE_DEBOUNCE_MS)
}

function save() {
  clearTimeout(saveTimer)
  saveTimer = undefined
  // Dropping the cache makes the next start load a snapshot, which holds what the skipped event did.
  if (skippedEvent || sinceReload) void clearCache(workspace)
  else void saveCache({ owner, workspace, build: BUILD_ID, replica: get().base })
}

/** Open one workspace: render its cached replica at once, then catch up from its seq. Without a cache, load the snapshot first. */
export async function startReplica(memberId: string, workspaceId: string, onSessionLost: () => void) {
  stopReplica()
  const mine = run
  owner = memberId
  workspace = workspaceId
  skippedEvent = false
  set({ phase: 'loading', error: null })
  const cached = await loadCache(owner, workspace)
  if (mine !== run) return
  if (cached) {
    set({ base: cached, view: project(cached, []), overlays: [], phase: 'ready' })
  } else {
    try {
      const base = fromSnapshot(await api.snapshot())
      if (mine !== run) return
      set({ base, view: project(base, []), overlays: [], phase: 'ready' })
      scheduleSave()
    } catch (e) {
      if (mine !== run) return
      set({ phase: 'failed', error: e instanceof Error ? e.message : 'Could not load' })
      return
    }
  }
  stopSync = followLog({
    seq: () => get().base.seq,
    onEvents: receiveEvents,
    onLive: (live) => set({ live }),
    onCaughtUp: (caughtUp) => set({ caughtUp }),
    onDropped: () => {
      // The stream carries no status code: ask the API whether the session is still good.
      api.me().catch((e) => {
        if (e instanceof ApiError && e.status === 401) onSessionLost()
      })
    },
  })
}

export function stopReplica() {
  run++
  stopSync?.()
  stopSync = null
  if (saveTimer) save()
  clearTimeout(reloadTimer)
  sinceReload = null
  workspace = ''
  set({ phase: 'cold', base: EMPTY_REPLICA, view: EMPTY_REPLICA, overlays: [], live: false, caughtUp: false })
}

/** Forget every workspace on this device (sign out). */
export async function wipeReplica() {
  clearTimeout(saveTimer)
  saveTimer = undefined
  stopReplica()
  await clearCache()
}

/** The issues on screen whose history is shown, once for each place that shows it. */
const shownHistories = new Set<{ key: string }>()

/** Fetch an issue's history once it is opened, and keep it whole until the returned function is called. */
export function showHistory(key: string): () => void {
  const shown = { key }
  shownHistories.add(shown)
  void loadHistory(key)
  return () => void shownHistories.delete(shown)
}

async function loadHistory(key: string) {
  const mine = run
  try {
    const { history } = await api.issue(key)
    if (mine === run) setBase(mergeHistory(get().base, key, history))
  } catch {
    // The issue may be gone or the network down: the history already held stays.
  }
}

let overlayId = 0

/** Show a change now. The returned `drop` takes it away again. */
function stage(local: LogEvent[]) {
  const events = local.map((e) => ({ ...e, seq: LOCAL_SEQ }))
  const overlay: Overlay = { id: ++overlayId, events, confirmedSeq: null, since: null, own: [], taken: [] }
  show([...get().overlays, overlay])
  const change = (to: Partial<Overlay>) => show(get().overlays.map((o) => (o.id === overlay.id ? { ...o, ...to } : o)))
  /** `own`: what the server answered with, when it accepted the write. */
  const drop = (own: number[] = []) => {
    const now = get().overlays.find((o) => o.id === overlay.id)
    if (now) show(retire(get().overlays, { ...now, own: own.length ? own : now.own }))
  }
  return { overlay, change, drop }
}

const show = (overlays: Overlay[]) => set({ overlays, view: project(get().base, overlays) })

/**
 * Send a staged change. The local copy stays until the log has delivered what
 * the server answered. On an error it is dropped and a toast says why.
 */
async function transmit(staged: ReturnType<typeof stage>, send: () => Promise<Written>, quiet = false): Promise<boolean> {
  const standing = standingHandler()
  if (standing?.claims(staged.overlay.events)) {
    // A write to data only this client holds: keep it there, and let the staged copy go.
    standing.accept(staged.overlay.events)
    return staged.drop(), true
  }
  try {
    staged.change({ since: get().base.seq })
    const { events } = await send()
    const own = events.map((e) => e.seq)
    const confirmedSeq = own.reduce((m, seq) => Math.max(m, seq), 0)
    if (confirmedSeq <= get().base.seq) return staged.drop(own), true
    staged.change({ confirmedSeq, own })
    setTimeout(() => staged.drop(), CONFIRM_TIMEOUT_MS)
    return true
  } catch (e) {
    staged.drop()
    if (!quiet) showToast(e instanceof Error ? e.message : 'Something went wrong', 'x')
    return false
  }
}

/**
 * Optimistic write: show `local` at once, send it, reconcile when the log catches up.
 * `quiet` leaves the failure to the caller, which has its own way of saying so.
 */
export function commit(local: LogEvent[], send: () => Promise<Written>, quiet = false): Promise<boolean> {
  return transmit(stage(local), send, quiet)
}

/**
 * Show `local` now and send it once `first` has settled: an Undo goes out after
 * the write it takes back. When `first` failed there is nothing to take back,
 * so the local copy goes and nothing is sent.
 */
export async function commitAfter(first: Promise<boolean>, local: LogEvent[], send: () => Promise<Written>): Promise<boolean> {
  const staged = stage(local)
  const made = currentWorkspace()
  if (await first) return transmit(staged, () => inWorkspace(made, send))
  staged.drop()
  return false
}

export const localEvent = (actor: string, kind: string, issueKey: string | null, payload: object): LogEvent => ({
  seq: LOCAL_SEQ,
  at: Date.now(),
  actor,
  kind,
  issue_key: issueKey,
  payload,
})
