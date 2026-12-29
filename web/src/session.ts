import { create } from 'zustand'
import { api, ApiError, isUnreachable, SERVER_UNREACHABLE, setUnauthenticatedHandler, type Me, type Member } from './api'
import { loadMe, saveMe, wipes } from './replica/idb'
import { wipeReplica } from './replica/store'
import { keepTrying } from './retry'
import { forgetDeleted } from './shell/deletedWorkspace'
import { forgetViews } from './shell/latestView'
import { forgetCodes } from './shell/setup/device'
import { forgetWorkspaces, setWorkspaces, useWorkspaces } from './shell/workspaces'
import { clearSignOut, markSignOut, onSignOutElsewhere, sendSignOut, settleSignOut, signOutPending } from './signOutMark'
import { forgetDrafts } from './views/decision/draft'
import { forgetPulse } from './views/pulse/store'
import { deleteDraftFiles, forgetUnsent } from './views/unsent'

type Session = {
  /** `loading` until the first `/api/me` answers or fails. `unreachable`: it failed, and nothing was kept here. */
  status: 'loading' | 'unreachable' | 'signed-out' | 'signed-in'
  member: Member | null
  busy: boolean
  error: string | null
  boot: () => Promise<void>
  login: (email: string, password: string) => Promise<void>
  /** Take over a member the server just signed in (a sign-up, an accepted invite). The page opens the workspace. */
  adopt: (me: Me) => void
  logout: () => Promise<void>
}

const SIGNED_OUT = { status: 'signed-out', member: null } as const

export const useSession = create<Session>((set, get) => ({
  status: 'loading',
  member: null,
  busy: false,
  error: null,

  async boot() {
    stopTrying()
    stopListening()
    stopListening = onSignOutElsewhere(sessionLost)
    if (signOutPending()) {
      // Cleared again: the page may have closed before the sign-out was done.
      await wipe()
      signedOut()
      return finishSignOut()
    }
    if (await askWho()) return
    const kept = await loadMe()
    if (get().status === 'loading') {
      if (kept) get().adopt(kept)
      else set({ status: 'unreachable' })
    }
    stop = keepTrying(askWho)
  },

  async login(email, password) {
    set({ busy: true, error: null })
    try {
      await settleSignOut()
      get().adopt(await api.login(email, password))
      set({ busy: false })
    } catch (e) {
      set({ busy: false, error: messageOf(e) })
    }
  },

  adopt({ workspaces, ...member }) {
    clearSignOut()
    setWorkspaces(workspaces ?? [])
    set({ status: 'signed-in', member, error: null })
    void saveMe({ ...member, workspaces: workspaces ?? [] }, wipes())
  },

  async logout() {
    markSignOut()
    stopTrying()
    // While the session still can. Not waited for: a sign-out is never held up by it.
    deleteDraftFiles()
    await sendSignOut()
    await wipe()
    signedOut()
    finishSignOut()
  },
}))

/** Bumps with every sign-out: what was asked before it is about a session that is gone. */
let signOuts = 0
/** Stops the retry under way. */
let stop = () => {}
let stopListening = () => {}

function stopTrying() {
  stop()
  stop = () => {}
}

/** Asks who is signed in, and does what the answer says. False while the server gives none: only a 401 signs out. */
async function askWho(): Promise<boolean> {
  const before = signOuts
  let me: Me
  try {
    me = await api.me()
  } catch (e) {
    if (before !== signOuts) return true
    if (!(e instanceof ApiError && e.status === 401)) return false
    sessionLost()
    return true
  }
  if (before !== signOuts || signOutPending()) return true
  const shown = useSession.getState().member
  if (shown && shown.id !== me.id) {
    // Someone else signed in meanwhile. A new page holds nothing of the last one.
    await wipe()
    window.location.reload()
    return true
  }
  useSession.getState().adopt(me)
  return true
}

/** Until the server has heard a sign-out, keeps telling it. */
function finishSignOut() {
  if (signOutPending()) stop = keepTrying(async () => !signOutPending() || sendSignOut())
}

/** Clears what this device keeps of my workspaces. The Pulse stops first, so no late answer is saved after the clearing. */
function wipe() {
  forgetPulse()
  forgetUnsent()
  forgetDrafts()
  forgetCodes()
  forgetViews()
  return wipeReplica()
}

function signedOut() {
  signOuts++
  stopTrying()
  // Signed out before the list empties: the kept member is not written again from an empty one.
  useSession.setState({ ...SIGNED_OUT, error: null })
  forgetWorkspaces()
  forgetDeleted()
}

/** The server no longer knows this session. */
export function sessionLost() {
  void wipe()
  signedOut()
}

setUnauthenticatedHandler(sessionLost)

// The list of workspaces changes while signed in: what is kept follows it.
useWorkspaces.subscribe(({ list }, before) => {
  const { status, member } = useSession.getState()
  if (status === 'signed-in' && member && list !== before.list) void saveMe({ ...member, workspaces: list }, wipes())
})

function messageOf(e: unknown): string {
  // Signing in is not a write: the form says what is wrong with the line.
  if (isUnreachable(e)) return SERVER_UNREACHABLE
  return e instanceof Error ? e.message : 'Something went wrong'
}
