import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Workspace, WorkspaceWaiting } from '../api'
import type { LogEvent } from '../replica/types'
import { setCurrentWorkspace } from './workspace'
import { openWorkspace, useWorkspaces } from './workspaces'
import { answerHeld, answerTakenBack, elsewhere, forgetWaiting, startWaiting, stopWaiting, useWaiting, WAITING_REFETCH_MS, waitingEvents } from './waiting'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'member', owners: [] })
const [home, lab, club] = [workspace('w1', 'home'), workspace('w2', 'lab'), workspace('w3', 'club')]
const row = (slug: string, unread: number, pending: number): WorkspaceWaiting => ({ slug, name: slug, role: 'member', unread, pending })
const event = (kind: string, slug: string | null, payload: object = {}): LogEvent => ({ seq: 1, at: 1, actor: 'leo', kind, issue_key: null, workspace: slug, payload })

let fetch: ReturnType<typeof vi.fn>
const reads = (path: string) => fetch.mock.calls.filter(([p]) => p === path).length

beforeEach(async () => {
  vi.useFakeTimers()
  fetch = vi.fn(async (path: string) => new Response(JSON.stringify(path === '/api/workspaces' ? [home, lab] : [row('home', 1, 1), row('lab', 2, 1)]), { status: 200 }))
  vi.stubGlobal('fetch', fetch)
  useWorkspaces.setState({ list: [home, lab], open: null, former: {} })
  openWorkspace(home)
  startWaiting()
  await vi.advanceTimersByTimeAsync(0)
  fetch.mockClear()
})
afterEach(() => {
  stopWaiting()
  setCurrentWorkspace('')
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe('what waits in the other workspaces', () => {
  it('is their unread and pending together, without the workspace on screen, and only where there is some', () => {
    const rows = [row('home', 4, 4), row('lab', 2, 1), row('club', 0, 0)]
    expect(elsewhere([home, lab, club], rows, 'w1')).toEqual([{ workspace: lab, unread: 2, pending: 1, count: 3 }])
  })
})

describe('the counts are read again', () => {
  it('once for a burst of news in another workspace', async () => {
    waitingEvents([event('comment.created', 'lab')])
    await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS - 1)
    waitingEvents([event('request.created', 'lab'), event('request.answered', 'lab')])
    await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS - 1)
    expect(reads('/api/me/workspaces')).toBe(0)
    await vi.advanceTimersByTimeAsync(1)
    expect(reads('/api/me/workspaces')).toBe(1)
  })

  it.each<[string, string, string]>([
    ['what happens on screen', 'comment.created', 'home'],
    ['what cannot change a count', 'issue.ranked', 'lab'],
  ])('not for %s', async (_, kind, slug) => {
    waitingEvents([event(kind, slug)])
    await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS)
    expect(fetch).not.toHaveBeenCalled()
  })

  it('with the list of workspaces, when one changed', async () => {
    waitingEvents([event('workspace.member_added', 'club')])
    await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS)
    expect(reads('/api/workspaces')).toBe(1)
    expect(reads('/api/me/workspaces')).toBe(1)
  })
})

describe('the workspace I leave', () => {
  const pendingAtHome = () => useWaiting.getState().rows.find((r) => r.slug === 'home')?.pending
  const leaveHome = async () => {
    openWorkspace(lab)
    startWaiting()
    await vi.advanceTimersByTimeAsync(0)
  }

  it('does not count a request I answered there, though the server holds the answer for its Undo', async () => {
    answerHeld('r1')
    await leaveHome()
    expect(pendingAtHome()).toBe(0)
  })

  it('counts what the server says once the answer is written', async () => {
    answerHeld('r1')
    await leaveHome()
    waitingEvents([event('request.answered', 'home', { id: 'r1' })])
    await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS)
    expect(pendingAtHome()).toBe(1)
  })

  it('counts a request whose answer I took back', async () => {
    answerHeld('r1')
    answerTakenBack('r1')
    await leaveHome()
    expect(pendingAtHome()).toBe(1)
  })

  it('shows no count from before I opened it', () => {
    forgetWaiting('w1')
    expect(useWaiting.getState().rows.map((r) => r.slug)).toEqual(['lab'])
  })
})

it('someone in one workspace has no counts to read', async () => {
  useWorkspaces.setState({ list: [home] })
  waitingEvents([event('comment.created', null)])
  await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS)
  expect(fetch).not.toHaveBeenCalled()
})

it('an answer that comes after the workspaces were left is dropped', async () => {
  waitingEvents([event('comment.created', 'lab')])
  await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS - 1)
  stopWaiting()
  await vi.advanceTimersByTimeAsync(WAITING_REFETCH_MS)
  expect(useWaiting.getState().rows).toEqual([])
})
