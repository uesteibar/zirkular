// What the tests of the first steps share: a board by the names of set-up.json, and a server that is not there.
import { act } from 'react'
import { vi } from 'vitest'
import { api, type Member, type Workspace } from '../../api'
import { useReplica } from '../../replica/store'
import { useSession } from '../../session'
import { useMenu } from '../../ui/menu'
import { setCurrentWorkspace } from '../workspace'
import { useWorkspaces } from '../workspaces'
import { boardOf } from './parity'

export const T0 = 75_000
export const CODE_MS = 600_000
/** An agent has 60 seconds to react. */
export const TOO_LONG_MS = 61_000

export const NEW = ['personal']
export const IN = [...NEW, 'lark', 'bike', 'setup']
export const ASKED = [...IN, 'picks']
export const SENT = [...IN, 'picks_sent']
export const ADDED = [...SENT, 'picks_heard', 'backlog']
export const YES = [...ADDED, 'rule_yes', 'rule_heard']
export const DONE = [...YES, 'setup_done', 'two_done', 'claimed_by_itself']

let workspaces = 0
/** A workspace of its own for each test: what a device keeps goes by its id. */
export const useHome = (role: Workspace['role'] = 'owner') => {
  const home: Workspace = { id: `s${++workspaces}`, slug: 'home', name: 'Home', role, owners: [] }
  useWorkspaces.setState({ list: [home], open: home.id })
  setCurrentWorkspace('home')
}

/** What the server says is on the board. `held`: an answer that is on the screen and not out yet, by the board without it. */
export const board = (names: string[], { before, caughtUp = true }: { before?: string[]; caughtUp?: boolean } = {}) => {
  const view = boardOf(names)
  useReplica.setState({ base: before ? boardOf(before) : view, view, overlays: [], held: [], phase: 'ready', live: true, caughtUp, fresh: false })
}
export const sees = (...args: Parameters<typeof board>) => act(async () => board(...args))
export const wait = (ms: number) => act(async () => void (await vi.advanceTimersByTimeAsync(ms)))

/** The start of a test: the owner of an empty workspace, and what was copied so far. */
export function stage() {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  vi.useFakeTimers({ now: T0 })
  let codes = 0
  const copied: string[] = []
  Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText: async (t: string) => void copied.push(t) } })
  vi.spyOn(api, 'createConnectCode').mockImplementation(async () => ({ code: `CODE-${++codes}`, expires_at: Date.now() + CODE_MS }))
  vi.spyOn(api, 'issue').mockRejectedValue(new Error('no server here'))
  // jsdom has no layout, and the focus goes only to what is drawn.
  vi.spyOn(Element.prototype, 'getClientRects').mockReturnValue([{}] as unknown as DOMRectList)
  useSession.setState({ member: { id: 'u1', name: 'Nora Vidal', short: 'Nora' } as Member })
  useMenu.setState({ menu: null, lastClosed: null })
  useHome()
  board(NEW)
  return { copied }
}
