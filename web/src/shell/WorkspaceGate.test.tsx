// @vitest-environment jsdom
import { act, StrictMode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation, useNavigate, type NavigateFunction } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Workspace } from '../api'
import { useReplica } from '../replica/store'
import type { Member } from '../replica/types'
import { useSession } from '../session'
import { useUi } from '../ui/state'
import { latestView } from './latestView'
import { WorkspaceGate } from './WorkspaceGate'
import { closeWorkspace, useWorkspaces } from './workspaces'

// What a workspace syncs and draws is not what is under test: only where the address leads.
vi.mock('../replica/store', async (original) => ({ ...(await original<object>()), startReplica: async () => {}, stopReplica: () => {} }))
vi.mock('./Frame', () => ({ Frame: () => null }))
vi.mock('./waiting', () => ({ useWaitingFeed: () => {} }))

let root: Root
let host: HTMLElement
let at = ''
let go: NavigateFunction

function Probe() {
  at = useLocation().pathname
  go = useNavigate()
  return null
}

const workspace = (id: string, slug: string) => ({ id, slug, name: slug, role: 'member' }) as Workspace

async function visit(url: string) {
  await act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <StrictMode>
        <MemoryRouter initialEntries={['/home/my', url]} initialIndex={1}>
          <Probe />
          <Routes>
            <Route element={<WorkspaceGate />}>
              <Route index />
              <Route path=":workspace/*" />
            </Route>
          </Routes>
        </MemoryRouter>
      </StrictMode>,
    )
  })
}

const asked = () => useUi.getState().connect

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  useSession.setState({ member: { id: 'u1' } as Member })
  useWorkspaces.setState({ list: [workspace('w1', 'team'), workspace('w2', 'home')], open: null, former: {} })
  useReplica.setState({ phase: 'loading' })
  useUi.setState({ connect: false })
  localStorage.setItem('zk-workspace', 'home')
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  closeWorkspace()
  localStorage.clear()
})

describe('/connect', () => {
  it('opens the connect sheet in the workspace used last', async () => {
    await visit('/connect')
    expect(at).toBe('/home/decisions')
    expect(useWorkspaces.getState().open).toBe('w2')
    expect(asked()).toBe(true)
  })

  it('does not ask again after Back, or on the page it led to', async () => {
    await visit('/connect')
    await act(async () => useUi.getState().setConnect(false))
    await act(async () => void go(-1))
    expect(at).toBe('/home/my')
    expect(asked()).toBe(false)
  })

  it('is the only address that asks', async () => {
    await visit('/home/decisions')
    expect(asked()).toBe(false)
  })

  it('leads someone in no workspace to the page that says so, with no sheet', async () => {
    useWorkspaces.setState({ list: [] })
    await visit('/connect')
    expect(host.textContent).toContain('You are in no workspace')
    expect(asked()).toBe(false)
  })
})

describe('the latest view', () => {
  it('is kept for each workspace as I move about in it, never under the one I came from', async () => {
    await visit('/team/issue/ZIR-1')
    await act(async () => go('/home/project/p1'))
    await act(async () => go('/home/nope'))
    expect([latestView('w1'), latestView('w2')]).toEqual(['issue/ZIR-1', 'project/p1'])
  })
})
