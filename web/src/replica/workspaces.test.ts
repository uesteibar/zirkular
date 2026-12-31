import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SERVER_UNREACHABLE, type Workspace } from '../api'
import { RETRY_MIN_MS } from '../retry'
import { setCurrentWorkspace } from '../shell/workspace'
import { openWorkspace, useWorkspaces } from '../shell/workspaces'
import * as idb from './idb'
import { commitAfter, localEvent, onLogEvents, receiveAnswer, receiveEvents, startReplica, stopReplica, useReplica } from './store'
import type { LogEvent, Snapshot } from './types'

const home: Workspace = { id: 'w-home', slug: 'home', name: 'Home', role: 'owner', owners: ['ada'] }
const lab: Workspace = { id: 'w-lab', slug: 'lab', name: 'Lab', role: 'owner', owners: ['ada'] }

const issue = (title: string) => ({ key: 'APP-1', project_id: 'p1', title, status: 'todo' })
const snapshot = (seq: number, title: string) => ({ seq, members: [{ id: 'ada', revoked_at: null }], projects: [], epics: [], labels: [], issues: [issue(title)] }) as unknown as Snapshot
const retitled = (seq: number, workspace: string, title: string): LogEvent => ({
  seq,
  at: seq,
  actor: 'ada',
  kind: 'issue.updated',
  issue_key: 'APP-1',
  workspace,
  payload: { title: { from: '', to: title } },
})
const title = () => useReplica.getState().view.issues['APP-1']?.title

/** A server that answers `/api/snapshot` by workspace, when `answer` lets it. */
function serve(snapshots: Record<string, () => Snapshot | Promise<Snapshot>>) {
  const fetch = vi.fn(async (path: string) => {
    const url = new URL(path, 'http://zirkular.test')
    const body = url.pathname === '/api/workspaces' ? [home, lab] : await snapshots[url.searchParams.get('workspace') ?? '']!()
    return new Response(JSON.stringify(body), { status: 200 })
  })
  vi.stubGlobal('fetch', fetch)
  return fetch
}

async function open(w: Workspace) {
  openWorkspace(w)
  await startReplica('ada', w.id, () => {})
}

beforeEach(() => {
  vi.stubGlobal('EventSource', class { close() {} addEventListener() {} })
  useWorkspaces.setState({ list: [home, lab], open: null, former: {} })
})
afterEach(() => {
  stopReplica()
  setCurrentWorkspace('')
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  vi.useRealTimers()
})

describe('the replica of the workspace on screen', () => {
  it('takes only its own events, and its cursor passes the others', async () => {
    serve({ home: () => snapshot(5, 'Home issue') })
    await open(home)
    receiveEvents([retitled(6, 'lab', 'Lab issue'), retitled(7, 'home', 'New title'), retitled(8, 'lab', 'Lab again')])
    expect(title()).toBe('New title')
    expect(useReplica.getState().base.seq).toBe(8)
  })

  it('tells who follows the log what is for this workspace, and all of it', async () => {
    serve({ home: () => snapshot(5, 'Home issue') })
    await open(home)
    const follower = vi.fn()
    const stop = onLogEvents(follower)
    const [there, here] = [retitled(6, 'lab', 'A'), retitled(7, 'home', 'B')]
    receiveEvents([there, here])
    stop()
    expect(follower).toHaveBeenCalledWith([here], [there, here])
  })

  it('is not filled by the answer of a workspace left before it came', async () => {
    let late!: (s: Snapshot) => void
    serve({ home: () => new Promise((r) => (late = r)), lab: () => snapshot(5, 'Lab issue') })
    const first = open(home)
    await vi.waitFor(() => expect(late).toBeDefined())
    await open(lab)
    late(snapshot(5, 'Home issue'))
    await first
    expect(title()).toBe('Lab issue')
  })

  it('is saved under its workspace', async () => {
    vi.useFakeTimers()
    const saved = vi.spyOn(idb, 'saveCache').mockResolvedValue()
    serve({ home: () => snapshot(5, 'Home issue') })
    await open(home)
    await vi.advanceTimersByTimeAsync(1_000)
    expect(saved).toHaveBeenCalledWith(expect.objectContaining({ owner: 'ada', workspace: 'w-home' }))
  })

  it('keeps what is new when it is left before the save', async () => {
    const saved = vi.spyOn(idb, 'saveCache').mockResolvedValue()
    serve({ home: () => snapshot(5, 'Home issue') })
    await open(home)
    receiveEvents([retitled(6, 'home', 'New title')])
    stopReplica()
    expect(saved.mock.lastCall![0].replica.issues['APP-1']!.title).toBe('New title')
  })
})

describe('a snapshot read again while the log goes on', () => {
  const joined = (seq: number): LogEvent => ({ seq, at: seq, actor: 'ada', kind: 'workspace.member_added', issue_key: null, workspace: 'home', payload: { id: 'w-home', member: 'eve' } })

  it('keeps an event that came after it was taken', async () => {
    const answers = [snapshot(5, 'Old'), snapshot(6, 'As of the snapshot')]
    serve({ home: () => answers.shift()! })
    await open(home)
    receiveEvents([joined(6)])
    receiveEvents([retitled(7, 'home', 'Newer than the snapshot')])
    await vi.waitFor(() => expect(answers).toHaveLength(0))
    await vi.waitFor(() => expect(title()).toBe('Newer than the snapshot'))
    expect(useReplica.getState().base.seq).toBe(7)
  })
})

it('an Undo that waited goes to the workspace it was made in', async () => {
  const fetch = serve({ home: () => snapshot(5, 'Home issue'), lab: () => snapshot(5, 'Lab issue') })
  await open(home)
  let first!: (ok: boolean) => void
  const { api } = await import('../api')
  const undone = commitAfter(new Promise((r) => (first = r)), [localEvent('ada', 'issue.restored', 'APP-1', issue('x'))], () => api.restoreIssue('APP-1'))
  setCurrentWorkspace('lab')
  first(true)
  await undone
  expect(fetch.mock.calls.map(([path]) => path)).toContain('/api/issues/APP-1/restore?workspace=home')
})

describe('the answers the stream has not reached', () => {
  const held = () => useReplica.getState().held.map((e) => e.seq)

  it('are gone with their workspace, and one that comes for it later is left out', async () => {
    serve({ home: () => snapshot(5, 'Home issue'), lab: () => snapshot(5, 'Lab issue') })
    await open(home)
    receiveAnswer([retitled(8, 'home', 'Held at home')])
    expect(title()).toBe('Held at home')
    await open(lab)
    receiveAnswer([retitled(9, 'home', 'Late from home')])
    expect(held()).toEqual([])
    expect(title()).toBe('Lab issue')
    expect(useReplica.getState().base.seq).toBe(5)
  })

  const joined: LogEvent = { seq: 6, at: 6, actor: 'ada', kind: 'workspace.member_added', issue_key: null, workspace: 'home', payload: { id: 'w-home', member: 'eve' } }
  const reloadTo = async (answer: Snapshot) => {
    const answers = [snapshot(5, 'Old'), answer]
    serve({ home: () => answers.shift()! })
    await open(home)
    receiveAnswer([retitled(9, 'home', 'What I wrote')])
    receiveEvents([joined])
    await vi.waitFor(() => expect(useReplica.getState().base.seq).toBe(answer.seq))
  }

  it('stay over a snapshot read again from before them', async () => {
    await reloadTo(snapshot(7, 'As of the snapshot'))
    expect(title()).toBe('What I wrote')
    expect(held()).toEqual([9])
  })

  it('give way to a snapshot that is past them', async () => {
    await reloadTo(snapshot(10, 'Newer than what I wrote'))
    expect(title()).toBe('Newer than what I wrote')
    expect(held()).toEqual([])
  })
})

describe('a workspace with nothing kept, and no server', () => {
  const away = () => Promise.reject(new TypeError('Failed to fetch'))
  let followed: string[]
  beforeEach(() => {
    vi.useFakeTimers()
    followed = []
    vi.stubGlobal(
      'EventSource',
      class {
        constructor(url: string) {
          followed.push(url)
        }
        close() {}
        addEventListener() {}
      },
    )
  })

  it('says so, tries again by itself, and then opens and follows the log', async () => {
    const answers: (() => Snapshot | Promise<Snapshot>)[] = [away, away, () => snapshot(5, 'Home issue')]
    serve({ home: () => answers.shift()!() })
    await open(home)
    expect(useReplica.getState()).toMatchObject({ phase: 'failed', error: SERVER_UNREACHABLE })
    await vi.advanceTimersByTimeAsync(RETRY_MIN_MS)
    expect(useReplica.getState().phase).toBe('failed')
    await vi.advanceTimersByTimeAsync(2 * RETRY_MIN_MS)
    expect(useReplica.getState().phase).toBe('ready')
    expect(title()).toBe('Home issue')
    expect(followed).toEqual(['/api/sync?after=5&activity=1'])
  })

  it('keeps what an answer told while its first snapshot was on the way', async () => {
    let late!: (s: Snapshot) => void
    const answers: (() => Snapshot | Promise<Snapshot>)[] = [away, () => new Promise((r) => (late = r))]
    serve({ home: () => answers.shift()!() })
    await open(home)
    await vi.advanceTimersByTimeAsync(RETRY_MIN_MS)
    receiveAnswer([retitled(9, 'home', 'What I wrote')])
    late(snapshot(5, 'As of the snapshot'))
    await vi.advanceTimersByTimeAsync(0)
    expect(title()).toBe('What I wrote')
    expect(followed).toEqual(['/api/sync?after=5&activity=1'])
  })

  it('stops trying once another workspace is opened', async () => {
    const fetch = serve({ home: away, lab: () => snapshot(5, 'Lab issue') })
    await open(home)
    await open(lab)
    const asked = fetch.mock.calls.length
    await vi.advanceTimersByTimeAsync(60_000)
    expect(fetch).toHaveBeenCalledTimes(asked)
    expect(title()).toBe('Lab issue')
  })
})
