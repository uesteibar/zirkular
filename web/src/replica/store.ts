import { create } from 'zustand'
import { api, ApiError } from '../api'
import { startAction, type Action } from '../shell/action'
import { refreshWorkspaces, useWorkspaces } from '../shell/workspaces'
import { showToast } from '../ui/toast'
import { BUILD_ID, clearCache, loadCache, saveCache } from './idb'
import { receiveActivities } from './agentActivity'
import { applyLocal, uncovered, type Overlay } from './covered'
import { foundDone, noteSeen, settle, type Answer } from './settle'
import { subjectsOf } from './subjects'
import { applyEvent, applyEvents, fromSnapshot, isKnownKind, KIND, LOCAL_SEQ, mergeHistory } from './reducer'
import { routeEvents, type Place, type Routed } from './route'
import { onStandingChange, standingEvents, standingHandler } from './standing'
import { followLog } from './sync'
import { keepTrying } from '../retry'
import { EMPTY_REPLICA, type LogEvent, type Replica } from './types'

const SAVE_DEBOUNCE_MS = 400
/** Between two tries to read the snapshot again. */
const RELOAD_RETRY_MS = 5_000

type ReplicaStore = {
  phase: 'cold' | 'loading' | 'ready' | 'failed'
  /** The snapshot and the stream, in log order: what is cached, and where the stream resumes. */
  base: Replica
  /** Events that writes answered with and the stream has not reached, by `seq`. Never cached. */
  held: LogEvent[]
  /** `told` with the writes still in flight on top: what the screen shows. */
  view: Replica
  overlays: Overlay[]
  /** Whether the sync stream is connected. */
  live: boolean
  /** Whether what the server had on connect is in: until then an unknown id may just not be here yet. */
  caughtUp: boolean
  /** Whether this workspace opened with what the server has, and not with what was kept here. */
  fresh: boolean
  error: string | null
}

export const useReplica = create<ReplicaStore>(() => ({
  phase: 'cold',
  base: EMPTY_REPLICA,
  held: [],
  view: EMPTY_REPLICA,
  overlays: [],
  live: false,
  caughtUp: false,
  fresh: false,
  error: null,
}))

let memo: { base: Replica; held: LogEvent[]; replica: Replica } | null = null

/** What the server has told us: `base` with the held answers on it. The same object for the same two. */
export function told({ base, held }: Pick<ReplicaStore, 'base' | 'held'>): Replica {
  if (memo?.base !== base || memo.held !== held) memo = { base, held, replica: applyEvents(base, held) }
  return memo.replica
}

/** Request events carry the request's id; a write in flight on one makes what the screen shows a guess. */
const REQUEST_KINDS = new Set<string>([KIND.requestCreated, KIND.requestAnswered, KIND.requestReopened, KIND.requestResolved])

/**
 * A request as the server told it, or undefined while a write on it is on its way: what its
 * agent reads. The screen's copy may lack what the server fills in (labels, `changed`).
 */
export function settledRequest(s: Pick<ReplicaStore, 'base' | 'held' | 'overlays'>, id: string) {
  const writing = s.overlays.some((o) => o.events.some((e) => REQUEST_KINDS.has(e.kind) && e.payload?.id === id))
  return writing ? undefined : told(s).requests[id]
}

const get = useReplica.getState
const set = useReplica.setState

const project = (s: Pick<ReplicaStore, 'base' | 'held' | 'overlays'>) => {
  const replica = told(s)
  return uncovered(replica, s.overlays).reduce(applyLocal, standingEvents().reduce(applyEvent, replica))
}

onStandingChange(() => set({ view: project(get()) }))

/** Set what the server told or what is in flight, and the screen with it. A write the log has caught up with goes. */
function show(to: Partial<Pick<ReplicaStore, 'base' | 'held' | 'overlays' | 'phase' | 'error'>>) {
  const next = { ...get(), ...to }
  const overlays = settle(next.overlays, told(next), next.base.seq)
  set({ ...to, overlays, view: project({ ...next, overlays }) })
}

/** Look again at what is over: something outside the log ended a write. */
export const resettle = () => show({})

/** The held events `base` has not reached: one it has is never applied over what came after it. */
const ahead = (held: LogEvent[], base: Replica) => held.filter((e) => e.seq > base.seq)

function setBase(base: Replica, overlays = get().overlays) {
  show({ base, held: ahead(get().held, base), overlays })
  scheduleSave()
}

/** `mine` is what the workspace on screen takes of a batch; `all` is the batch, with what happened in the others. */
type LogFollower = (mine: LogEvent[], all: LogEvent[]) => void
const followers = new Set<LogFollower>()

/** Follow the log's events beside the replica, for what it does not hold (the Inbox's rows). */
export function onLogEvents(follower: LogFollower): () => void {
  followers.add(follower)
  return () => void followers.delete(follower)
}

/**
 * The events a write answered with: shown at once, and held until the stream reaches them. They do not move the
 * cursor, because the stream may still have to bring events below them.
 */
export function receiveAnswer(events: LogEvent[]) {
  const { events: mine, reload } = routed(events)
  const { base, held } = get()
  const bySeq = new Map([...held, ...mine].map((e) => [e.seq, e]))
  show({ held: ahead([...bySeq.values()].sort((a, b) => a.seq - b.seq), base) })
  for (const follow of followers) follow(mine, events)
  if (reload) void reloadSnapshot()
}

/** Events from the stream: they move `base` and settle the writes they cover. */
export function receiveEvents(events: LogEvent[]) {
  const { events: mine, reload } = routed(events)
  if (mine.some((e) => !isKnownKind(e.kind))) skippedEvent = true
  sinceReload?.push(...mine)
  const base = applyEvents(get().base, mine)
  // Past the events of the other workspaces too: the stream carries them all, and resumes after this.
  setBase({ ...base, seq: events.reduce((seq, e) => Math.max(seq, e.seq), base.seq) }, noteSeen(get().overlays, mine))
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
/** How many snapshots came over what the replica had. */
let reloads = 0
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
    // What the server had written before the read is in it, also when it named no event the stream would bring now.
    const written = new Set(get().overlays.filter((o) => o.delivered && !o.unwritten).map((o) => o.id))
    const snapshot = await api.snapshot()
    if (mine !== run || since !== sinceReload) return
    const before = get().base
    sinceReload = null
    reloads++
    setBase(applyEvents({ ...fromSnapshot(snapshot), history: before.history }, since), get().overlays.filter((o) => !written.has(o.id)))
    // Accepted while it was read: the snapshot may have it or not, and the next one has.
    if (get().overlays.some((o) => o.delivered && !o.unwritten)) void reloadSnapshot()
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
  const follow = () => {
    stopSync = followLog({
      seq: () => get().base.seq,
      onEvents: receiveEvents,
      onActivities: receiveActivities,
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
  /** An answer may have come first, and the stream has yet to bring its events. */
  const open = (base: Replica) => show({ base, held: ahead(get().held, base), phase: 'ready', error: null })
  if (cached) {
    open(cached)
    return follow()
  }
  /** Nothing to show yet, so the server has to answer. True once there is no more to try here. */
  const first = async () => {
    try {
      const base = fromSnapshot(await api.snapshot())
      if (mine !== run) return true
      open(base)
      set({ fresh: true })
      scheduleSave()
      follow()
      return true
    } catch (e) {
      if (mine !== run) return true
      set({ phase: 'failed', error: e instanceof Error ? e.message : 'Could not load' })
      return false
    }
  }
  if (!(await first()) && mine === run) stopSync = keepTrying(first)
}

export function stopReplica() {
  run++
  stopSync?.()
  stopSync = null
  if (saveTimer) save()
  clearTimeout(reloadTimer)
  sinceReload = null
  workspace = ''
  receiveActivities([])
  set({ phase: 'cold', base: EMPTY_REPLICA, held: [], view: EMPTY_REPLICA, overlays: [], live: false, caughtUp: false, fresh: false })
}

/** Forget every workspace on this device (sign out). */
export async function wipeReplica() {
  clearTimeout(saveTimer)
  saveTimer = undefined
  stopReplica()
  unanswered.clear()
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

/**
 * Show a change now. `drop` takes it away again, and `waits` tells whether it is still there. A write with nothing to
 * show leaves nothing on the screen.
 */
function stage(local: LogEvent[]) {
  const events = local.map((e) => ({ ...e, seq: LOCAL_SEQ }))
  const overlay: Overlay = { id: ++overlayId, events, confirmedSeq: null, delivered: null, unwritten: false, since: null, seen: [], own: [], taken: [] }
  if (events.length) show({ overlays: [...get().overlays, overlay] })
  const change = (to: Partial<Overlay>) => show({ overlays: get().overlays.map((o) => (o.id === overlay.id ? { ...o, ...to } : o)) })
  const drop = () => show({ overlays: get().overlays.filter((o) => o.id !== overlay.id) })
  const waits = () => get().overlays.some((o) => o.id === overlay.id)
  return { overlay, change, drop, waits }
}

/** Say nothing of a failure; a function is told what it was. */
export type Quiet = boolean | ((error: unknown) => void)

/** The newest event any answer or the stream told of: what is sent now comes after it in the log. */
const newest = () => get().overlays.reduce((seq, o) => Math.max(seq, o.confirmedSeq ?? 0), told(get()).seq)

/**
 * Send a staged change. Resolves when the server accepts it; the local copy stays until the log has
 * brought it, however long that takes. On an error it is dropped and a toast says why.
 */
async function transmit(staged: ReturnType<typeof stage>, send: () => Promise<Answer>, quiet: Quiet = false): Promise<boolean> {
  const standing = standingHandler()
  if (standing?.claims(staged.overlay.events)) {
    // A write to data only this client holds: keep it there, and let the staged copy go.
    standing.accept(staged.overlay.events)
    return staged.drop(), true
  }
  try {
    staged.change({ since: newest() })
    const reloaded = reloads
    const answer = await send()
    const own = answer.events.map((e) => e.seq)
    if (own.length) staged.change({ own, confirmedSeq: Math.max(...own) })
    else {
      staged.change({ delivered: answer.delivered ?? foundDone(answer), unwritten: !!answer.unwritten })
      // Its event may lie under a snapshot that came meanwhile, and then the stream never brings it.
      if (reloaded !== reloads && staged.waits()) void reloadSnapshot()
    }
    return true
  } catch (e) {
    staged.drop()
    if (typeof quiet === 'function') quiet(e)
    else if (!quiet) showToast(e instanceof Error ? e.message : 'Something went wrong', 'x')
    return false
  }
}

/**
 * How long a write holds the later ones about the same thing, from when it goes out. A request has no time limit of its
 * own, because one given up may still be in: this is only about when the next one is sent, and takes nothing off the screen.
 */
export const TURN_LIMIT_MS = 20_000

/** Settles with `sent`, or when it has had `TURN_LIMIT_MS`. */
function inTime(sent: Promise<boolean>): Promise<unknown> {
  let timer: ReturnType<typeof setTimeout>
  const late = new Promise((resolve) => (timer = setTimeout(resolve, TURN_LIMIT_MS)))
  return Promise.race([sent, late]).finally(() => clearTimeout(timer))
}

/** A write whose turn is not over, and the keys and ids it changes or names. `over`: it has its answer, or had its time. */
type Unanswered = { about: string[]; over: Promise<unknown> }
const unanswered = new Set<Unanswered>()

export type Turn = {
  /** What the write is about and `local` does not say: the neighbours of a drop, or all of it when nothing shows. */
  names?: (string | undefined)[]
  /** The action it is part of, when that started earlier: the write goes to its workspace. */
  act?: Action
  /** Goes out without waiting: the page is closing. */
  now?: boolean
}

/** Comments are only added, and nothing else says what they say: they neither wait nor are waited for. */
const ordered = (local: LogEvent[]) => local.filter((e) => e.kind !== KIND.commentCreated)

/**
 * Hands a write its turn: the server gets the writes about one thing in the order they were made. `send` runs at once
 * when nothing is before it, `first` included. A refused write has had its turn too. Keys repeat between workspaces, so
 * the one the write goes to is part of what it is about.
 */
function inTurn(local: LogEvent[], act: Action, { names = [], now }: Turn, send: () => Promise<boolean>, first?: Promise<boolean>) {
  const things = [...ordered(local).flatMap(subjectsOf), ...names.filter((n) => n !== undefined)]
  const about = things.map((thing) => `${act.workspace}/${thing}`)
  const earlier = now ? [] : [...unanswered].filter((w) => w.about.some((thing) => about.includes(thing))).map((w) => w.over)
  if (first) earlier.push(inTime(first))
  const turn = earlier.length ? Promise.all(earlier) : null
  const answered = turn ? turn.then(send) : send()
  const write = { about, over: turn ? turn.then(() => inTime(answered)) : inTime(answered) }
  unanswered.add(write)
  const done = () => void unanswered.delete(write)
  void answered.then(done)
  void write.over.then(done)
  return answered
}

/**
 * Optimistic write: show `local` at once, send it, reconcile when the log catches up.
 * `quiet` leaves the failure to the caller, which has its own way of saying so.
 */
export function commit(local: LogEvent[], send: () => Promise<Answer>, quiet: Quiet = false, turn: Turn = {}): Promise<boolean> {
  const staged = stage(local)
  const act = turn.act ?? startAction()
  return inTurn(local, act, turn, () => transmit(staged, () => act.send(send), quiet))
}

/**
 * Show `local` now and send it after `first`: an Undo goes out after the write it takes back. When `first` was refused
 * there is nothing to take back, so the local copy goes and nothing is sent. One with no answer in time may be in, so
 * the Undo goes out.
 */
export function commitAfter(first: Promise<boolean>, local: LogEvent[], send: () => Promise<Answer>, turn: Turn = {}): Promise<boolean> {
  const staged = stage(local)
  const act = turn.act ?? startAction()
  let refused = false
  void first.then((ok) => (refused = !ok))
  const go = async () => {
    if (!refused) return transmit(staged, () => act.send(send))
    staged.drop()
    return false
  }
  return inTurn(local, act, turn, go, first)
}

export const localEvent = (actor: string, kind: string, issueKey: string | null, payload: object): LogEvent => ({
  seq: LOCAL_SEQ,
  at: Date.now(),
  actor,
  kind,
  issue_key: issueKey,
  payload,
})
