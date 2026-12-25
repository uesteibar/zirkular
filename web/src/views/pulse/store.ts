import { create } from 'zustand'
import { api, ApiError, isUnreachable } from '../../api'
import { BUILD_ID, loadPulse, savePulse } from '../../replica/idb'
import { useReplica } from '../../replica/store'
import type { LogEvent } from '../../replica/types'
import { remember, stored } from '../../ui/state'
import { toggled } from '../scope/scope'
import { DEFAULT_PICKS, known, only, pulseQuery, readPicks, refreshWait, type FilterSlot, type Picks, type PulseAnswer } from './pulse'

/** Each workspace keeps its own period and picks, on this device. */
const picksKey = (workspace: string) => `zk-pulse:${workspace}`

/** What a proxy answers when it cannot reach the server behind it: as far from the server as no network. */
const NOT_REACHED: readonly number[] = [502, 503, 504]

type PulseStore = {
  /** Whose page this is, and of which workspace. */
  owner: string
  workspace: string
  /** What the selectors hold now. The answer on the page can still be the one before. */
  picks: Picks
  answer: PulseAnswer | null
  /** The last request did not reach the server, so the page is as old as its answer. */
  offline: boolean
  /** The server refused the last request. */
  failed: boolean
}

const CLOSED: PulseStore = { owner: '', workspace: '', picks: DEFAULT_PICKS, answer: null, offline: false, failed: false }

export const usePulse = create<PulseStore>(() => CLOSED)

const { getState: get, setState: set } = usePulse

/** Bumps with every request, and when the page closes: only the answer to the newest request is shown. */
let asked = 0
let askedAt = 0
let waiting = false
/** Something changed while a request was out, which may have been answered before it. */
let changedSince = false
let timer: ReturnType<typeof setTimeout> | undefined

const zone = () => Intl.DateTimeFormat().resolvedOptions().timeZone

/** Asks now, for what the selectors hold. */
export async function refreshPulse() {
  stopWaiting()
  const mine = asked
  const { owner, workspace, picks } = get()
  if (!workspace) return
  askedAt = Date.now()
  waiting = true
  try {
    const answer = await api.pulse(pulseQuery(picks, useReplica.getState().view, zone()))
    if (mine !== asked) return
    set({ answer, offline: false, failed: false })
    void savePulse({ owner, workspace, build: BUILD_ID, answer })
  } catch (e) {
    if (mine !== asked) return
    const refused = e instanceof ApiError && !isUnreachable(e) && !NOT_REACHED.includes(e.status)
    set({ offline: !refused, failed: refused })
  }
  waiting = false
  if (changedSince) refreshSoon()
}

function stopWaiting() {
  clearTimeout(timer)
  timer = undefined
  asked++
  waiting = false
  changedSince = false
}

/** One request for everything that happens until the limit allows it. */
function refreshSoon() {
  if (timer) return
  if (waiting) {
    changedSince = true
    return
  }
  timer = setTimeout(() => void refreshPulse(), refreshWait(askedAt, Date.now()))
}

/** Whether the tab is at the back, where nobody reads it. */
export const inBack = () => typeof document !== 'undefined' && document.hidden

/** Events of the workspace on screen. In a tab at the back they wait: coming to the front refreshes. */
export function pulseEvents(events: LogEvent[]) {
  if (events.length && !inBack()) refreshSoon()
}

/** Shows what is already here for this reader and workspace, and asks for the news. */
export function openPulse(owner: string, workspace: string) {
  const now = get()
  if (now.owner !== owner || now.workspace !== workspace) {
    set({ ...CLOSED, owner, workspace, picks: readPicks(stored(picksKey(workspace), '')) })
    void loadPulse(owner, workspace).then((saved) => {
      const { owner: who, workspace: where, answer } = get()
      if (saved && !answer && who === owner && where === workspace) set({ answer: saved })
    })
  }
  void refreshPulse()
}

/** The page closed. Its last answer stays, for the next time it opens. */
export const leavePulse = stopWaiting

/** Signed out: nothing of it may stay. */
export function forgetPulse() {
  stopWaiting()
  set(CLOSED)
}

function keep(change: Partial<Picks>) {
  const picks = { ...get().picks, ...change }
  remember(picksKey(get().workspace), JSON.stringify(picks))
  set({ picks })
  void refreshPulse()
}

export const pickPeriod = (period: string) => keep({ period })
export const togglePick = (slot: FilterSlot, id: string) => keep({ [slot]: toggled(get().picks[slot], id) })
export const clearPicks = (slot: FilterSlot) => keep({ [slot]: [] })
export const showOnly = (member: string) => keep({ members: only(known(get().picks.members, useReplica.getState().view.members), member) })

/** The browser lost its connection. */
export const lostPulse = () => set({ offline: true })
