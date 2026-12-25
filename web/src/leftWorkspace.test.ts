import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Member } from './api'
import { removeMember, setComplexity, setDueDate, updateIssue } from './replica/actions'
import { applyEvents } from './replica/reducer'
import { commit, commitAfter, useReplica } from './replica/store'
import { EMPTY_REPLICA, type LogEvent } from './replica/types'
import { dismissWaitingAsk } from './replica/waiting'
import { useSession } from './session'
import { moveNow } from './shell/move'
import { setCurrentWorkspace } from './shell/workspace'
import { showToast, resetToasts } from './ui/toast'
import { lastToast } from './ui/toast.testkit'
import { api } from './api'

const created: LogEvent = {
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ACME-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
}

/** The server holds every answer until the test gives it. */
let answers: ((r: Response) => void)[] = []
const ok = (body: object = { events: [] }) => new Response(JSON.stringify(body), { status: 200 })
const refused = () => new Response(JSON.stringify({ error: { code: 'conflict', message: 'Someone else changed it' } }), { status: 409 })

async function answer(r: Response) {
  answers.shift()!(r)
  await vi.advanceTimersByTimeAsync(0)
}

/** What a switch does to the address: the workspace on screen is left, then the next one opens. */
function switchWorkspace() {
  setCurrentWorkspace('')
  setCurrentWorkspace('work')
}

const toast = () => lastToast()

describe('an answer that comes after its workspace was left', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    answers = []
    vi.stubGlobal('fetch', vi.fn(() => new Promise<Response>((resolve) => answers.push(resolve))))
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
    setCurrentWorkspace('home')
  })
  afterEach(() => {
    vi.runOnlyPendingTimers()
    dismissWaitingAsk()
    setCurrentWorkspace('')
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  const writes: [string, () => Promise<unknown>, object?][] = [
    ['due date', () => setDueDate('ACME-1', { day: '2026-12-30', time: null })],
    ['complexity', () => setComplexity('ACME-1', 'deep')],
    ['move into Waiting', () => updateIssue('ACME-1', { status: 'waiting', note: 'Waiting on Ada' })],
    ['move to another project', () => moveNow('ACME-1', 'p2'), { issue: { key: 'BETA-1', project_id: 'p2' }, moved: { issues: [{ from: 'ACME-1', to: 'BETA-1' }] }, events: [] }],
  ]

  it.each(writes)('raises no toast for a %s: its Undo would act here', async (_name, write, body) => {
    const sent = write()
    switchWorkspace()
    await answer(ok(body))
    await sent
    expect(toast()).toBeNull()
  })

  it.each(writes)('raises the toast for a %s while its workspace is still on screen', async (_name, write, body) => {
    const sent = write()
    await answer(ok(body))
    await sent
    expect(toast()?.undo).toBeDefined()
  })

  it('says nothing of a success that offers no Undo either', async () => {
    useReplica.setState((s) => ({ view: { ...s.view, members: { u2: { id: 'u2', short: 'bo' } as Member } } }))
    const sent = removeMember('u2')
    switchWorkspace()
    await answer(ok())
    await sent
    expect(toast()).toBeNull()
  })

  it('still says that a write was lost, with no action that would run here', async () => {
    const sent = commit([], () => api.updateIssue('ACME-1', { title: 'x' }))
    switchWorkspace()
    await answer(refused())
    await sent
    expect(toast()?.message).toBe('Someone else changed it')
  })

  it('offers no retry of a lost write in the next workspace', async () => {
    const sent = api.updateIssue('ACME-1', { title: 'x' }).catch(() => showToast('Could not save', 'x', () => {}, 'Retry'))
    switchWorkspace()
    await answer(refused())
    await sent
    expect(toast()?.message).toBe('Could not save')
    expect(toast()?.undo).toBeUndefined()
  })

  it('counts a write that waited and went out after the switch as made there', async () => {
    let done = (_ok: boolean) => {}
    const first = new Promise<boolean>((resolve) => (done = resolve))
    const sent = commitAfter(first, [], () => api.updateIssue('ACME-1', { title: 'x' })).then(() => showToast('Restored'))
    switchWorkspace()
    done(true)
    await vi.advanceTimersByTimeAsync(0)
    await answer(ok())
    await sent
    expect(toast()).toBeNull()
  })

  it('takes a new slug for the workspace on screen for the same workspace', async () => {
    const sent = setComplexity('ACME-1', 'deep')
    setCurrentWorkspace('house')
    await answer(ok())
    await sent
    expect(toast()?.undo).toBeDefined()
  })

  it('leaves later toasts of the workspace on screen alone', async () => {
    const sent = setComplexity('ACME-1', 'deep')
    switchWorkspace()
    await answer(ok())
    await sent
    await vi.advanceTimersByTimeAsync(0)
    showToast('Link copied', 'link')
    expect(toast()?.message).toBe('Link copied')
  })
})
