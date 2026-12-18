import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../api'
import { useSession } from '../session'
import { answerRequest, createEpic, deleteEpic, deleteIssue, deleteProject, describeEpic, inviteAgent, removeAgent, renameEpic, renameProject, setDueDate, updateIssue } from './actions'
import { applyEvents } from './reducer'
import { receiveEvents, useReplica } from './store'
import { EMPTY_REPLICA, type LogEvent } from './types'
import { useToast } from '../ui/toast'

const created: LogEvent = {
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ZIR-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
}
const deleted: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'issue.deleted', issue_key: 'ZIR-1', payload: { key: 'ZIR-1', title: 'First', project_id: 'p1' } }

const held = () => !!useReplica.getState().view.issues['ZIR-1']
const overlays = () => useReplica.getState().overlays
const restoredSlice = () => ({ issue: applyEvents(EMPTY_REPLICA, [created]).issues['ZIR-1'], comments: [], requests: [], links: [], mentions: [] })

describe('deleteIssue', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => vi.useRealTimers())

  it('removes the issue and sends the DELETE at once, and it stays gone once the log confirms it', async () => {
    const send = vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    deleteIssue('ZIR-1')
    expect(held()).toBe(false)
    expect(send).toHaveBeenCalledWith('ZIR-1')
    receiveEvents([deleted])
    await vi.advanceTimersByTimeAsync(0)
    expect(held()).toBe(false)
    expect(overlays()).toHaveLength(0)
  })

  it('Undo shows the issue again at once and sends the restore once the delete is in', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    const restored: LogEvent = { seq: 3, at: 3_000, actor: 'u1', kind: 'issue.restored', issue_key: 'ZIR-1', payload: restoredSlice() }
    const restore = vi.spyOn(api, 'restoreIssue').mockResolvedValue({ events: [restored] } as never)
    const undone = deleteIssue('ZIR-1')!.undo()
    expect(held()).toBe(true)
    expect(restore).not.toHaveBeenCalled()
    receiveEvents([deleted])
    expect(await undone).toBe(true)
    expect(restore).toHaveBeenCalledWith('ZIR-1')
    expect(held()).toBe(true)
    receiveEvents([restored])
    expect(held()).toBe(true)
    expect(overlays()).toHaveLength(0)
  })

  it('Undo of a delete the server refused sends nothing', async () => {
    vi.spyOn(api, 'deleteIssue').mockRejectedValue(new Error('no'))
    const restore = vi.spyOn(api, 'restoreIssue')
    expect(await deleteIssue('ZIR-1')!.undo()).toBe(false)
    expect(restore).not.toHaveBeenCalled()
    expect(held()).toBe(true)
    expect(overlays()).toHaveLength(0)
  })
})

describe('answers', () => {
  const asked: LogEvent = { seq: 2, at: 2_000, actor: 'a1', kind: 'request.created', issue_key: 'ZIR-1', payload: { id: 'r1', to: 'u1', type: 'question', title: 'Why?', body: '', options: [] } }
  const answered: LogEvent = { seq: 3, at: 3_000, actor: 'u1', kind: 'request.answered', issue_key: 'ZIR-1', payload: { id: 'r1', kind: 'answer', text: 'Because' } }
  const reopened: LogEvent = { seq: 4, at: 4_000, actor: 'u1', kind: 'request.reopened', issue_key: 'ZIR-1', payload: { id: 'r1' } }
  const state = () => useReplica.getState().view.requests['r1']!.state

  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created, asked])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })

  it('an answer goes out at once, and Undo takes it back with a reopen', async () => {
    const answer = vi.spyOn(api, 'answer').mockResolvedValue({ events: [answered] })
    const reopen = vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [reopened] } as never)
    const handle = answerRequest('r1', { kind: 'answer', text: 'Because' })!
    expect(state()).toBe('answered')
    expect(answer).toHaveBeenCalledWith('r1', { kind: 'answer', text: 'Because' })
    const undone = handle.undo()
    expect(state()).toBe('pending')
    expect(await undone).toBe(true)
    expect(reopen).toHaveBeenCalledWith('r1')
    receiveEvents([answered, reopened])
    expect(state()).toBe('pending')
    expect(overlays()).toHaveLength(0)
  })
})

describe('projects', () => {
  const project = ev0('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }, 2)
  const gone = ev0('project.deleted', { id: 'p1', key: 'ZIR', name: 'Zirkular', issues: 1 }, 3)
  const shown = () => !!useReplica.getState().view.projects['p1']

  function ev0(kind: string, payload: object, seq: number): LogEvent {
    return { seq, at: seq * 1000, actor: 'u1', kind, issue_key: null, payload }
  }

  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [created, project])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => vi.useRealTimers())

  it('deleting hides the project and its issues and sends the DELETE at once', async () => {
    const send = vi.spyOn(api, 'deleteProject').mockResolvedValue()
    deleteProject('p1')
    expect(shown()).toBe(false)
    expect(held()).toBe(false)
    expect(send).toHaveBeenCalledWith('p1')
    receiveEvents([gone])
    await vi.advanceTimersByTimeAsync(0)
    expect(shown()).toBe(false)
    expect(overlays()).toHaveLength(0)
  })

  it('Undo brings the project and its issues back at once and sends the restore', async () => {
    vi.spyOn(api, 'deleteProject').mockResolvedValue()
    const restore = vi.spyOn(api, 'restoreProject').mockResolvedValue({ events: [] })
    const undone = deleteProject('p1')!.undo()
    expect(shown()).toBe(true)
    expect(held()).toBe(true)
    receiveEvents([gone])
    expect(await undone).toBe(true)
    expect(restore).toHaveBeenCalledWith('p1')
  })

  it('renaming shows the new name at once and sends only a real change', async () => {
    const send = vi.spyOn(api, 'renameProject').mockResolvedValue({ events: [] })
    expect(await renameProject('p1', '  Zirkular ')).toBe(true)
    expect(send).not.toHaveBeenCalled()
    const done = renameProject('p1', 'Board')
    expect(useReplica.getState().view.projects['p1']!.name).toBe('Board')
    await done
    expect(send).toHaveBeenCalledWith('p1', 'Board')
  })
})

describe('agents of a personal project', () => {
  const agentsOf = () => useReplica.getState().view.projects['pp']!.agents ?? []

  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [
      { seq: 1, at: 1_000, actor: 'u1', kind: 'project.created', issue_key: null, payload: { id: 'pp', key: 'ANA', name: 'Ana', owner_id: 'u1' } },
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })

  it('shows an invited agent at once and tells the server', async () => {
    const send = vi.spyOn(api, 'updateProjectAgents').mockResolvedValue({ events: [] })
    const done = inviteAgent('pp', 'a1')
    expect(agentsOf()).toEqual(['a1'])
    expect(await done).toBe(true)
    expect(send).toHaveBeenCalledWith('pp', { invite: ['a1'] })
  })

  it('takes a removed agent out at once, and puts it back when the server refuses', async () => {
    useReplica.setState({ base: applyEvents(useReplica.getState().base, [{ seq: 2, at: 2_000, actor: 'u1', kind: 'project.agent_invited', issue_key: null, payload: { id: 'pp', member: 'a1' } }]) })
    useReplica.setState({ view: useReplica.getState().base })
    vi.spyOn(api, 'updateProjectAgents').mockRejectedValue(new Error('no'))
    const done = removeAgent('pp', 'a1')
    expect(agentsOf()).toEqual([])
    expect(await done).toBe(false)
    expect(agentsOf()).toEqual(['a1'])
  })
})

describe('epics', () => {
  const epic = ev0('epic.created', { id: 'e1', project_id: 'p1', name: 'Sync', description: 'Offline' }, 2)
  const assigned = { ...created, seq: 3, kind: 'issue.updated', payload: { epic: { from: null, to: 'e1' } } }
  const emptied = { ...assigned, seq: 4, payload: { epic: { from: 'e1', to: null } } }
  const gone = ev0('epic.deleted', { id: 'e1', project_id: 'p1', name: 'Sync', issues: 1 }, 5)
  const shown = () => !!useReplica.getState().view.epics['e1']
  const epicOf = () => useReplica.getState().view.issues['ZIR-1']!.epic_id

  function ev0(kind: string, payload: object, seq: number): LogEvent {
    return { seq, at: seq * 1000, actor: 'u1', kind, issue_key: null, payload }
  }

  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [created, ev0('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }, 1), epic, assigned])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => vi.useRealTimers())

  it('renaming and describing show at once and send only a real change', async () => {
    const rename = vi.spyOn(api, 'updateEpic').mockResolvedValue({ events: [] })
    expect(await renameEpic('e1', ' Sync ')).toBe(true)
    expect(await describeEpic('e1', 'Offline')).toBe(true)
    expect(rename).not.toHaveBeenCalled()
    const done = describeEpic('e1', '')
    expect(useReplica.getState().view.epics['e1']!.description).toBe('')
    await done
    expect(rename).toHaveBeenCalledWith('e1', { description: '' })
    await renameEpic('e1', 'Change log')
    expect(rename).toHaveBeenLastCalledWith('e1', { name: 'Change log' })
  })

  it('creating sends the trimmed name and description and resolves to the new id', async () => {
    const send = vi.spyOn(api, 'createEpic').mockResolvedValue({ events: [ev0('epic.created', { id: 'e2', project_id: 'p1', name: 'Billing', description: '' }, 6)], epic: { id: 'e2' } } as never)
    expect(await createEpic('p1', ' Billing ', '  ')).toBe('e2')
    expect(send).toHaveBeenCalledWith('p1', { name: 'Billing', description: '' })
    expect(useReplica.getState().view.epics['e2']).toBeDefined()
  })

  it('deleting hides the epic, takes its issues out of it and sends the DELETE at once', async () => {
    const send = vi.spyOn(api, 'deleteEpic').mockResolvedValue()
    deleteEpic('e1')
    expect(shown()).toBe(false)
    expect(epicOf()).toBeNull()
    expect(send).toHaveBeenCalledWith('e1')
    receiveEvents([emptied, gone])
    await vi.advanceTimersByTimeAsync(0)
    expect(shown()).toBe(false)
    expect(epicOf()).toBeNull()
    expect(overlays()).toHaveLength(0)
  })

  it('Undo brings the epic back with its issues in it at once and sends the restore', async () => {
    vi.spyOn(api, 'deleteEpic').mockResolvedValue()
    const restore = vi.spyOn(api, 'restoreEpic').mockResolvedValue({ events: [] })
    const undone = deleteEpic('e1')!.undo()
    expect(shown()).toBe(true)
    expect(epicOf()).toBe('e1')
    receiveEvents([emptied, gone])
    expect(await undone).toBe(true)
    expect(restore).toHaveBeenCalledWith('e1')
  })

  it('assigning an issue to an epic is a plain issue update', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    await updateIssue('ZIR-1', { epic_id: null })
    expect(send).toHaveBeenCalledWith('ZIR-1', { epic_id: null })
  })
})

describe('setDueDate', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    useToast.setState({ toast: null })
  })
  const dueOf = () => useReplica.getState().view.issues['ZIR-1']!.due_date

  it('shows the day at once, writes it, and Undo writes the day it was before', async () => {
    const set: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'issue.updated', issue_key: 'ZIR-1', payload: { due_date: { from: null, to: '2026-12-20' } } }
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [set] })
    const pending = setDueDate('ZIR-1', '2026-12-20')
    expect(dueOf()).toBe('2026-12-20')
    await pending
    receiveEvents([set])
    expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date: '2026-12-20' })
    useToast.getState().toast!.undo!()
    expect(dueOf()).toBeNull()
    await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date: null }))
  })

  it('writes nothing when the day does not change', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    expect(await setDueDate('ZIR-1', null)).toBe(true)
    expect(send).not.toHaveBeenCalled()
  })
})
