// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Workspace } from '../api'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type AgentRequest, type Replica } from '../replica/types'
import { sessionLost, useSession } from '../session'
import { forgetViews, goToWorkspace, keepView, latestView, listInstead, RESTORED } from './latestView'
import { setNavigator } from './navigator'
import { RestoredPage } from './RestoredPage'
import { leaveFor } from './WorkspaceDialogs'
import { switchTo } from './WorkspaceSwitcher'
import { useWorkspaces } from './workspaces'

type Fixture = {
  me: string
  replica: {
    projects: string[]
    epics: Record<string, string>
    issues: Record<string, string>
    recurrences: Record<string, string>
    requests: Partial<AgentRequest>[]
    members: string[]
    removed: string[]
  }
  cases: { name: string; web: string; list: string | null }[]
}

const fixture = JSON.parse(readFileSync(resolve(dirname(fileURLToPath(import.meta.url)), '../../../android/parity/latest-view.json'), 'utf8')) as Fixture

const byId = <T,>(ids: string[], row: (id: string) => T) => Object.fromEntries(ids.map((id) => [id, row(id)]))
const inProject = (rows: Record<string, string>) => byId(Object.keys(rows), (id) => ({ project_id: rows[id] }))

const { replica } = fixture
const view = {
  ...EMPTY_REPLICA,
  projects: byId(replica.projects, (id) => ({ id })),
  epics: inProject(replica.epics),
  views: inProject({ v1: 'p1' }),
  issues: inProject(replica.issues),
  recurrences: inProject(replica.recurrences),
  requests: byId(
    replica.requests.map((r) => r.id!),
    (id) => replica.requests.find((r) => r.id === id),
  ),
  members: { ...byId(replica.members, () => ({ revoked_at: null })), ...byId(replica.removed, () => ({ revoked_at: 1 })) },
} as unknown as Replica

const workspace = (id: string, slug: string) => ({ id, slug, name: slug, role: 'member', owners: [] }) as Workspace

let went: [string, unknown][] = []

beforeEach(() => {
  went = []
  setNavigator((to, options) => went.push([to, options?.state]))
  useWorkspaces.setState({ list: [workspace('w1', 'team'), workspace('w2', 'home')], open: 'w1', former: {} })
  window.history.pushState(null, '', '/team/issue/ZIR-1')
})
afterEach(() => localStorage.clear())

describe('the latest view of a workspace', () => {
  it('is what a switch there opens, each workspace with its own', () => {
    keepView('w1', '/team/issue/ZIR-1')
    keepView('w2', '/home/project/p1/epic/e1')
    switchTo(workspace('w2', 'home'))
    useWorkspaces.setState({ open: 'w2' })
    switchTo(workspace('w1', 'team'))
    expect(went).toEqual([
      ['/home/project/p1/epic/e1', RESTORED],
      ['/team/issue/ZIR-1', RESTORED],
    ])
  })

  it('leaves a switch as it was when there is none', () => {
    window.history.pushState(null, '', '/team/pulse')
    switchTo(workspace('w2', 'home'))
    expect(went).toEqual([['/home/pulse', undefined]])
  })

  it('is where leaving or deleting a workspace lands, in the next one', () => {
    keepView('w2', '/home/project/p1')
    leaveFor(workspace('w1', 'team'))
    expect(went).toEqual([['/home/project/p1', RESTORED]])
    expect(useWorkspaces.getState().list.map((w) => w.id)).toEqual(['w2'])
  })

  it('outlives a new slug, as it goes by the id', () => {
    keepView('w2', '/home/member/m1')
    goToWorkspace(workspace('w2', 'house'), '/house/my')
    expect(went).toEqual([['/house/member/m1', RESTORED]])
  })

  it('gives way to its list when its project is gone, not when only its view is', () => {
    expect(['epics', 'view/v1', 'view/v9'].map((page) => listInstead(view, fixture.me, `/team/project/p1/${page}`))).toEqual([null, null, null])
    expect(['epics', 'view/v1'].map((page) => listInstead(view, fixture.me, `/team/project/p9/${page}`))).toEqual(['projects', 'projects'])
  })

  it('is a page of the workspace: nothing else replaces it', () => {
    keepView('w1', '/team/decisions/r1')
    keepView('w2', '/home/project/p1/view/v1')
    expect(latestView('w2')).toBe('project/p1/view/v1')
    keepView('w2', '/home/project/p1/epics')
    expect(latestView('w2')).toBe('project/p1/epics')
    for (const other of ['/team', '/team/nope', '/team/issue/ZIR-1/more', '/connect']) keepView('w1', other)
    expect(latestView('w1')).toBe('decisions/r1')
  })

  it('is forgotten on sign-out', async () => {
    keepView('w1', '/team/my')
    sessionLost()
    expect(latestView('w1')).toBeNull()
  })

  it('reads nothing from a store that holds something else', () => {
    localStorage.setItem('zk-latest-view', '[')
    expect(latestView('w1')).toBeNull()
    forgetViews()
  })
})

describe('a restored page that is gone', () => {
  it.each(fixture.cases)('$name', ({ web, list }) => {
    expect(listInstead(view, fixture.me, `/team/${web}`)).toBe(list)
  })
})

describe('the page a switch restored', () => {
  let root: Root
  let host: HTMLElement
  let at = ''

  function Probe() {
    at = useLocation().pathname
    return null
  }

  const show = async (url: string, state?: unknown) => {
    await act(async () => {
      host = document.body.appendChild(document.createElement('div'))
      root = createRoot(host)
      root.render(
        <MemoryRouter initialEntries={[{ pathname: url, state }]}>
          <Probe />
          <RestoredPage>the page</RestoredPage>
        </MemoryRouter>,
      )
    })
  }
  const replicaIs = (to: Replica, caughtUp: boolean) => act(async () => useReplica.setState({ view: to, caughtUp }))

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
    useSession.setState({ member: { id: fixture.me } as never })
    useReplica.setState({ view: EMPTY_REPLICA, caughtUp: false })
  })
  afterEach(async () => {
    await act(async () => root.unmount())
    host.remove()
    vi.unstubAllGlobals()
  })

  it('waits for the replica before it gives up on it', async () => {
    await show('/team/issue/ZIR-9', RESTORED)
    expect([at, host.textContent]).toEqual(['/team/issue/ZIR-9', ''])
    await replicaIs(view, true)
    expect(at).toBe('/team/my')
  })

  it('shows one that the cache has, and leaves it when the replica says it is gone', async () => {
    await replicaIs(view, false)
    await show('/team/issue/ZIR-1', RESTORED)
    expect(host.textContent).toBe('the page')
    await replicaIs({ ...view, issues: {} }, true)
    expect(at).toBe('/team/my')
  })

  it('is judged once: what goes while it is on screen says so itself', async () => {
    await replicaIs(view, true)
    await show('/team/issue/ZIR-1', RESTORED)
    await replicaIs({ ...view, issues: {} }, true)
    expect([at, host.textContent]).toEqual(['/team/issue/ZIR-1', 'the page'])
  })

  it('is not a link: that one says what it says', async () => {
    await replicaIs(view, true)
    await show('/team/issue/ZIR-9')
    expect([at, host.textContent]).toEqual(['/team/issue/ZIR-9', 'the page'])
  })
})
