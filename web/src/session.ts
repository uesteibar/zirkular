import { create } from 'zustand'
import { api, ApiError, setUnauthenticatedHandler, type Me, type Member } from './api'
import { wipeReplica } from './replica/store'
import { forgetDeleted } from './shell/deletedWorkspace'
import { forgetWorkspaces, setWorkspaces } from './shell/workspaces'
import { forgetPulse } from './views/pulse/store'

type Session = {
  /** `loading` until the first `/api/me` answers. */
  status: 'loading' | 'signed-out' | 'signed-in'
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
    try {
      get().adopt(await api.me())
    } catch (e) {
      // 401 just means nobody is signed in; anything else is worth showing.
      const unauthenticated = e instanceof ApiError && e.status === 401
      set({ ...SIGNED_OUT, error: unauthenticated ? null : messageOf(e) })
    }
  },

  async login(email, password) {
    set({ busy: true, error: null })
    try {
      get().adopt(await api.login(email, password))
      set({ busy: false })
    } catch (e) {
      set({ busy: false, error: messageOf(e) })
    }
  },

  adopt({ workspaces, ...member }) {
    setWorkspaces(workspaces ?? [])
    set({ status: 'signed-in', member, error: null })
  },

  async logout() {
    await api.logout().catch(() => undefined)
    await wipe()
    signedOut()
  },
}))

/** Clears what this device keeps of my workspaces. The Pulse stops first, so no late answer is saved after the clearing. */
function wipe() {
  forgetPulse()
  return wipeReplica()
}

function signedOut() {
  forgetWorkspaces()
  forgetDeleted()
  useSession.setState({ ...SIGNED_OUT, error: null })
}

/** The server no longer knows this session. */
export function sessionLost() {
  void wipe()
  signedOut()
}

setUnauthenticatedHandler(sessionLost)

function messageOf(e: unknown): string {
  return e instanceof Error ? e.message : 'Something went wrong'
}
