/**
 * The order of the writes about one thing when their workspace is left (ZIR-293, ZIR-299). Keys repeat between
 * workspaces, so a write waits only for those that go to the same workspace as it does.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Member, Workspace } from '../api'
import { useSession } from '../session'
import { startAction } from '../shell/action'
import { setCurrentWorkspace } from '../shell/workspace'
import { closeWorkspace, openWorkspace, setWorkspaces, useWorkspaces } from '../shell/workspaces'
import { patchLeft, updateIssue } from './actions'
import { updateRecurrence } from './recurrenceActions'
import { receiveEvents, startReplica, stopReplica, useReplica } from './store'
import type { LogEvent, Snapshot } from './types'

const home = { id: 'w-home', slug: 'home', name: 'Home' } as Workspace
const lab = { id: 'w-lab', slug: 'lab', name: 'Lab' } as Workspace

const issue = { key: 'ACME-1', project_id: 'p1', title: 'Same key in both', status: 'todo', labels: [], rank: 'V' }
const snapshot = { seq: 5, members: [{ id: 'ane', revoked_at: null }], projects: [], epics: [], labels: [], issues: [issue], recurrences: [{ id: 'r1', text: 'every day', template: { title: 'Water', labels: [] } }] } as unknown as Snapshot

const written = (seq: number, workspace: string): LogEvent => ({ seq, at: seq, actor: 'ane', kind: 'issue.updated', issue_key: 'ACME-1', workspace, payload: { status: { from: 'todo', to: 'in_progress' } } })

/** The writes that went out, and the ones with no answer yet, first sent first. */
let sent: string[]
let pending: ((body?: object) => void)[]
let snapshots: number

const settled = () => new Promise((resolve) => setTimeout(resolve, 0))
async function answer(body: object = { events: [] }) {
  pending.shift()!(body)
  await settled()
}

async function open(w: Workspace) {
  openWorkspace(w)
  await startReplica('ane', w.id, () => {})
}
async function goTo(w: Workspace) {
  stopReplica()
  closeWorkspace()
  await open(w)
}

const overlays = () => useReplica.getState().overlays
const status = () => useReplica.getState().view.issues['ACME-1']!.status

beforeEach(async () => {
  sent = []
  pending = []
  snapshots = 0
  vi.stubGlobal('EventSource', class { close() {} addEventListener() {} })
  vi.stubGlobal(
    'fetch',
    vi.fn((path: string, init: RequestInit = {}) => {
      const url = new URL(path, 'http://zirkular.test')
      const reply = (body: object) => new Response(JSON.stringify(body), { status: 200 })
      if (url.pathname === '/api/snapshot') snapshots++
      if (url.pathname === '/api/snapshot') return Promise.resolve(reply(snapshot))
      if (url.pathname === '/api/workspaces') return Promise.resolve(reply(useWorkspaces.getState().list))
      sent.push(`${Object.values(JSON.parse(init.body as string)).join()} @${url.searchParams.get('workspace') ?? ''}`)
      return new Promise<Response>((resolve) => pending.push((body = {}) => resolve(reply(body))))
    }),
  )
  useSession.setState({ member: { id: 'ane' } as Member })
  useWorkspaces.setState({ list: [home, lab], open: null, former: {} })
  await open(home)
})
afterEach(async () => {
  while (pending.length) await answer()
  stopReplica()
  setCurrentWorkspace('')
  useWorkspaces.setState({ list: [], open: null, former: {} })
  vi.unstubAllGlobals()
})

describe('a later write of an action whose workspace was left', () => {
  it('waits for the change of the same issue before it, in its own workspace', async () => {
    const act = startAction()
    void updateIssue('ACME-1', { status: 'in_progress' })
    await goTo(lab)
    void patchLeft(act, 'ACME-1', { title: 'After' })
    await settled()
    expect(sent).toEqual(['in_progress @home'])
    await answer()
    expect(sent).toEqual(['in_progress @home', 'After @home'])
  })

  it('neither waits for a change of the same key on screen, nor holds it', async () => {
    const act = startAction()
    await goTo(lab)
    void updateIssue('ACME-1', { status: 'in_progress' })
    void patchLeft(act, 'ACME-1', { title: 'After' })
    expect(sent).toEqual(['in_progress @lab', 'After @home'])
    await answer()
    void updateIssue('ACME-1', { status: 'in_review' })
    expect(sent.at(-1)).toBe('in_review @lab')
  })

  it('leaves nothing on the screen of the other workspace', async () => {
    const act = startAction()
    await goTo(lab)
    const done = patchLeft(act, 'ACME-1', { status: 'in_progress' })
    expect(overlays()).toEqual([])
    await answer({ events: [written(9, 'home')] })
    expect(await done).toBe(true)
    expect(overlays()).toEqual([])
    expect(status()).toBe('todo')
  })

  it('waits for the change of the same recurrence before it', async () => {
    const act = startAction()
    void updateRecurrence('r1', { text: 'every week' })
    await goTo(lab)
    void updateRecurrence('r1', { text: 'every month' }, undefined, { act })
    await settled()
    expect(sent).toHaveLength(1)
    await answer({ recurrence: {}, events: [] })
    expect(sent).toHaveLength(2)
  })
})

describe('the answer to a change whose workspace was left', () => {
  it('does not have the workspace on screen read again', async () => {
    void updateIssue('ACME-1', { status: 'in_progress' })
    await goTo(lab)
    receiveEvents([{ seq: 6, at: 6, actor: 'ane', kind: 'workspace.member_added', issue_key: null, workspace: 'lab', payload: { id: 'w-lab', member: 'eve' } }])
    await settled()
    const before = snapshots
    await answer({ events: [] })
    expect(snapshots).toBe(before)
  })
})

describe('a change that waits while its workspace is left', () => {
  it('follows the new slug of its workspace', async () => {
    void updateIssue('ACME-1', { status: 'in_progress' })
    void updateIssue('ACME-1', { status: 'in_review' })
    await goTo(lab)
    setWorkspaces([{ ...home, slug: 'house' }, lab])
    await answer()
    expect(sent.at(-1)).toBe('in_review @house')
  })

  it('still waits after a new slug came for the workspace on screen', async () => {
    void updateIssue('ACME-1', { status: 'in_progress' })
    setWorkspaces([{ ...home, slug: 'house' }, lab])
    void updateIssue('ACME-1', { status: 'in_review' })
    expect(sent).toEqual(['in_progress @home'])
    await answer()
    expect(sent.at(-1)).toBe('in_review @house')
  })
})
