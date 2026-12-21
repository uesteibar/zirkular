import { create } from 'zustand'
import { api, ApiError, type Written } from '../api'
import { showToast } from '../ui/toast'
import { BUILD_ID, clearCache, loadCache, saveCache } from './idb'
import { applyEvent, applyEvents, fromSnapshot, isKnownKind, KIND, LOCAL_SEQ, mergeHistory } from './reducer'
import { onStandingChange, standingEvents, standingHandler } from './standing'
import { followLog } from './sync'
import { EMPTY_REPLICA, type LogEvent, type Replica } from './types'

const SAVE_DEBOUNCE_MS = 400
/** A confirmed write waits for the log to reach it; past this the local copy is dropped anyway. */
const CONFIRM_TIMEOUT_MS = 8_000

type Overlay = {
  id: number
  events: LogEvent[]
  /** Set once the server accepted the write: the highest seq it appended. */
  confirmedSeq: number | null
}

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
  overlays.reduce((r, o) => o.events.reduce(applyEvent, r), standingEvents().reduce(applyEvent, base))

onStandingChange(() => set({ view: project(get().base, get().overlays) }))

function setBase(base: Replica) {
  const overlays = settle(base, get().overlays)
  set({ base, overlays, view: project(base, overlays) })
  scheduleSave()
}

/** Drop writes the log has caught up with. */
function settle(base: Replica, overlays: Overlay[]) {
  return overlays.filter((o) => o.confirmedSeq === null || o.confirmedSeq > base.seq)
}

type LogFollower = (events: LogEvent[]) => void
const followers = new Set<LogFollower>()

/** Follow the log's events beside the replica, for what it does not hold (the Inbox's rows). */
export function onLogEvents(follower: LogFollower): () => void {
  followers.add(follower)
  return () => void followers.delete(follower)
}

/** Events from the log: they move the confirmed state and settle the writes they cover. */
export function receiveEvents(events: LogEvent[]) {
  if (events.some((e) => !isKnownKind(e.kind))) skippedEvent = true
  setBase(applyEvents(get().base, events))
  for (const follow of followers) follow(events)
}

let owner = ''
let stopSync: (() => void) | null = null
let saveTimer: ReturnType<typeof setTimeout> | undefined
/** An event this bundle cannot reduce went by: the cursor is past it, so nothing from here may be cached. */
let skippedEvent = false

function scheduleSave() {
  clearTimeout(saveTimer)
  saveTimer = setTimeout(() => {
    // Dropping the cache makes the next start load a snapshot, which holds what the skipped event did.
    if (skippedEvent) void clearCache()
    else void saveCache({ owner, build: BUILD_ID, replica: get().base })
  }, SAVE_DEBOUNCE_MS)
}

/** Render the cached replica at once, then catch up from its seq. Without a cache, load the snapshot first. */
export async function startReplica(memberId: string, onSessionLost: () => void) {
  stopReplica()
  owner = memberId
  skippedEvent = false
  set({ phase: 'loading', error: null })
  const cached = await loadCache(owner)
  if (cached) {
    set({ base: cached, view: project(cached, []), overlays: [], phase: 'ready' })
  } else {
    try {
      const base = fromSnapshot(await api.snapshot())
      set({ base, view: project(base, []), overlays: [], phase: 'ready' })
      scheduleSave()
    } catch (e) {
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
  stopSync?.()
  stopSync = null
  clearTimeout(saveTimer)
  set({ phase: 'cold', base: EMPTY_REPLICA, view: EMPTY_REPLICA, overlays: [], live: false, caughtUp: false })
}

/** Forget everything on this device (sign out). */
export async function wipeReplica() {
  stopReplica()
  await clearCache()
}

/** Fetch an issue's history once it is opened and fold it into the replica. */
export async function loadHistory(key: string) {
  try {
    const { history } = await api.issue(key)
    setBase(mergeHistory(get().base, key, history))
  } catch {
    // The issue may be gone or the network down: the history already held stays.
  }
}

let overlayId = 0

/** Show a change now. The returned `drop` takes it away again. */
function stage(local: LogEvent[]) {
  const overlay: Overlay = { id: ++overlayId, events: local.map((e) => ({ ...e, seq: LOCAL_SEQ })), confirmedSeq: null }
  set({ overlays: [...get().overlays, overlay], view: project(get().base, [...get().overlays, overlay]) })
  const drop = () => {
    const overlays = get().overlays.filter((o) => o.id !== overlay.id)
    set({ overlays, view: project(get().base, overlays) })
  }
  return { overlay, drop }
}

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
    const { events } = await send()
    const confirmedSeq = events.reduce((m, e) => Math.max(m, e.seq), 0)
    if (confirmedSeq <= get().base.seq) return staged.drop(), true
    const overlays = get().overlays.map((o) => (o.id === staged.overlay.id ? { ...o, confirmedSeq } : o))
    set({ overlays })
    setTimeout(staged.drop, CONFIRM_TIMEOUT_MS)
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
  if (await first) return transmit(staged, send)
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
