import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, OFFLINE_WRITE_REASON, type Member } from '../api'
import { useSession } from '../session'
import { addComment, removePicture, setPicture, answerRequest, createEpic, reopenRequest, setEpicArchived, deleteEpic, deleteIssue, deleteProject, describeEpic, moveIssue, putBack, pickAllowedAgent, renameEpic, renameProject, setComplexity, setProjectIcon, setDueDate, updateIssue, toggleLabel, saveText, SAVE_FAILED } from './actions'
import { applyEvents } from './reducer'
import { receiveEvents, settledRequest, useReplica, wipeReplica } from './store'
import { EMPTY_REPLICA, type LogEvent } from './types'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { dismissWaitingAsk, useWaitingAsk } from './waiting'
import { confirmClose } from './linkActions'
import { unlinkPullRequest } from '../views/pullRequests/actions'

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

beforeEach(() => wipeReplica())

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

describe('a title or description that cannot be saved', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => vi.unstubAllGlobals())

  it('fails with the offline words when the server is out of reach', async () => {
    vi.stubGlobal('fetch', async () => Promise.reject(new TypeError('Failed to fetch')))
    await expect(saveText('ZIR-1', 'title', 'Second')).rejects.toThrow(OFFLINE_WRITE_REASON)
  })

  it('fails as before when the server refuses it', async () => {
    vi.stubGlobal('fetch', async () => new Response('{"error":{"code":"invalid","message":"no"}}', { status: 422 }))
    await expect(saveText('ZIR-1', 'title', 'Second')).rejects.toThrow(SAVE_FAILED)
  })
})

describe('answers', () => {
  const asked: LogEvent = { seq: 2, at: 2_000, actor: 'a1', kind: 'request.created', issue_key: 'ZIR-1', payload: { id: 'r1', to: 'u1', title: 'Why?', blocks: [{ type: 'free_text', id: 'free_text' }] } }
  const answered: LogEvent = { seq: 3, at: 3_000, actor: 'u1', kind: 'request.answered', issue_key: 'ZIR-1', payload: { id: 'r1', values: { free_text: { type: 'free_text', text: 'Because' } } } }
  const reopened: LogEvent = { seq: 4, at: 4_000, actor: 'u1', kind: 'request.reopened', issue_key: 'ZIR-1', payload: { id: 'r1' } }
  const state = () => useReplica.getState().view.requests['r1']!.state
  const received = (id: string) => settledRequest(useReplica.getState(), id)

  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created, asked])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })

  it('an answer goes out at once, held, and Undo drops it before anything reaches the log', async () => {
    const answer = vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 8_000 })
    const reopen = vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [] } as never)
    const handle = answerRequest('r1', { values: { free_text: { type: 'free_text', text: 'Because' } } })!
    expect(state()).toBe('answered')
    expect(answer).toHaveBeenCalledWith('r1', { values: { free_text: { type: 'free_text', text: 'Because' } } }, { hold: true })
    const undone = handle.undo()
    expect(state()).toBe('pending')
    expect(await undone).toBe(true)
    expect(reopen).toHaveBeenCalledWith('r1')
    await vi.waitFor(() => expect(overlays()).toHaveLength(0))
    expect(state()).toBe('pending')
    expect(useReplica.getState().base.seq).toBe(2)
  })

  it('a held answer stays answered here until the log has it', async () => {
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 8_000 })
    answerRequest('r1', { values: { free_text: { type: 'free_text', text: 'Because' } } })
    await Promise.resolve()
    await Promise.resolve()
    expect(state()).toBe('answered')
    expect(overlays()).toHaveLength(1)
    receiveEvents([answered])
    await vi.waitFor(() => expect(overlays()).toHaveLength(0))
    expect(state()).toBe('answered')
  })

  it('Undo after the server wrote the answer is the usual reopen', async () => {
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 8_000 })
    const reopen = vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [reopened] } as never)
    const handle = answerRequest('r1', { values: { free_text: { type: 'free_text', text: 'Because' } } })!
    receiveEvents([answered])
    expect(await handle.undo()).toBe(true)
    expect(reopen).toHaveBeenCalledWith('r1')
    expect(state()).toBe('pending')
    receiveEvents([reopened])
    await vi.waitFor(() => expect(overlays()).toHaveLength(0))
    expect(state()).toBe('pending')
  })

  it('an answer the server refused is not undone: nothing was sent to take back', async () => {
    vi.spyOn(api, 'answer').mockRejectedValue(new Error('this request is already being answered'))
    const reopen = vi.spyOn(api, 'reopenRequest')
    const handle = answerRequest('r1', { values: { free_text: { type: 'free_text', text: 'Because' } } })!
    expect(await handle.undo()).toBe(false)
    expect(reopen).not.toHaveBeenCalled()
    expect(state()).toBe('pending')
    expect(overlays()).toHaveLength(0)
  })

  it('reopening an answered request shows it pending at once and sends the reopen', async () => {
    receiveEvents([answered])
    const reopen = vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [reopened] } as never)
    const done = reopenRequest('r1')
    expect(state()).toBe('pending')
    expect(await done).toBe(true)
    expect(reopen).toHaveBeenCalledWith('r1')
  })

  it('what the agent receives is the answer the log holds: nothing while it is on its way, then the server\'s', async () => {
    const withLabel: LogEvent = { ...answered, payload: { id: 'r1', values: { free_text: { type: 'free_text', text: 'Because', changed: true } } } }
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 8_000 })
    answerRequest('r1', { values: { free_text: { type: 'free_text', text: 'Because' } } })
    expect(state()).toBe('answered')
    expect(received('r1')).toBeUndefined()
    await Promise.resolve()
    expect(received('r1')).toBeUndefined()
    receiveEvents([withLabel])
    await vi.waitFor(() => expect(received('r1')?.answer?.values?.free_text).toEqual({ type: 'free_text', text: 'Because', changed: true }))
  })

  it('the ordinary Reopen while the answer is held takes it back like Undo: pending, with nothing left over, the moment the server answers', async () => {
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 8_000 })
    const reopen = vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [] } as never)
    answerRequest('r1', { values: { free_text: { type: 'free_text', text: 'Because' } } })
    await Promise.resolve()
    expect(state()).toBe('answered')
    const done = reopenRequest('r1')
    expect(state()).toBe('pending')
    expect(await done).toBe(true)
    expect(reopen).toHaveBeenCalledWith('r1')
    expect(state()).toBe('pending')
    expect(overlays()).toHaveLength(0)
    expect(useReplica.getState().base.seq).toBe(2)
  })

  it('a refused reopen leaves the answer standing', async () => {
    receiveEvents([answered])
    vi.spyOn(api, 'reopenRequest').mockRejectedValue(new Error('an answer can be taken back for ten minutes'))
    expect(await reopenRequest('r1')).toBe(false)
    expect(state()).toBe('answered')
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

describe('setProjectIcon', () => {
  const icon = () => useReplica.getState().view.projects['p1']!.icon
  const confirmed = (seq: number, from: string, to: string): LogEvent => ({ seq, at: seq * 1_000, actor: 'u1', kind: 'project.updated', issue_key: null, payload: { id: 'p1', icon: { from, to } } })

  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [{ seq: 1, at: 1_000, actor: 'u1', kind: 'project.created', issue_key: null, payload: { id: 'p1', key: 'OPS', name: 'Ops' } }])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
  })
  afterEach(() => vi.useRealTimers())

  it('shows the icon at once, sends it, and sends nothing for what is already set', async () => {
    const send = vi.spyOn(api, 'setProjectIcon').mockResolvedValue({ events: [confirmed(2, '', 'rocket')] })
    const done = setProjectIcon('p1', 'rocket')
    expect(icon()).toBe('rocket')
    expect(await done).toBe(true)
    expect(send).toHaveBeenCalledWith('p1', 'rocket')
    send.mockClear()
    await setProjectIcon('p1', 'rocket')
    expect(send).not.toHaveBeenCalled()
  })

  it('puts the default back with an empty name', async () => {
    const send = vi.spyOn(api, 'setProjectIcon').mockResolvedValueOnce({ events: [confirmed(2, '', 'rocket')] }).mockResolvedValueOnce({ events: [confirmed(3, 'rocket', '')] })
    await setProjectIcon('p1', 'rocket')
    const done = setProjectIcon('p1', '')
    expect(icon()).toBeUndefined()
    await done
    expect(send).toHaveBeenLastCalledWith('p1', '')
  })

  it('goes back to the old icon when the server refuses', async () => {
    vi.spyOn(api, 'setProjectIcon').mockRejectedValue(new ApiError(422, 'unprocessable', 'A personal project keeps its lock'))
    expect(await setProjectIcon('p1', 'rocket')).toBe(false)
    expect(icon()).toBeUndefined()
  })
})

describe('allowed agents', () => {
  const at = (seq: number, kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq, at: seq * 1_000, actor: 'u1', kind, issue_key, payload })
  const agent = (seq: number, id: string) => at(seq, 'member.joined', { id, kind: 'agent', name: id, short: id, avatar: 'orbit', email: null, role: null })
  const ops = () => useReplica.getState().view.projects['p1']!
  const assignee = () => useReplica.getState().view.issues['OPS-1']!.assignee_id

  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [
      agent(1, 'a1'),
      agent(2, 'a2'),
      at(3, 'project.created', { id: 'p1', key: 'OPS', name: 'Ops' }),
      { ...created, seq: 4, issue_key: 'OPS-1', payload: { ...created.payload, assignee_id: 'a1' } },
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => vi.useRealTimers())

  it('taking one agent out of an open project shows it at once with its issue unassigned, in one request', async () => {
    const send = vi.spyOn(api, 'updateProjectAgents').mockResolvedValue({ events: [] })
    pickAllowedAgent('p1', 'a1')
    expect(ops()).toMatchObject({ agent_access: 'selected', agents: ['a2'] })
    expect(assignee()).toBeNull()
    expect(send).toHaveBeenCalledTimes(1)
    expect(send).toHaveBeenCalledWith('p1', { remove: ['a1'] })
  })

  it('Undo opens the project to every agent again once the first write is in, and does not hand the issue back', async () => {
    const restricted = [
      at(5, 'project.agent_access', { id: 'p1', key: 'OPS', access: 'selected', agents: ['a2'] }),
      at(6, 'project.agent_removed', { id: 'p1', key: 'OPS', member: 'a1' }),
      at(7, 'issue.updated', { assignee: { from: 'a1', to: null } }, 'OPS-1'),
    ]
    const reopened = [
      at(8, 'project.agent_invited', { id: 'p1', key: 'OPS', member: 'a1' }),
      at(9, 'project.agent_access', { id: 'p1', key: 'OPS', access: 'all', agents: [] }),
    ]
    const send = vi
      .spyOn(api, 'updateProjectAgents')
      .mockResolvedValueOnce({ events: restricted })
      .mockResolvedValueOnce({ events: reopened })
    const undone = pickAllowedAgent('p1', 'a1')!.undo()
    expect(ops().agent_access).toBe('all')
    receiveEvents(restricted)
    expect(await undone).toBe(true)
    receiveEvents(reopened)
    expect(send).toHaveBeenLastCalledWith('p1', { agent_access: 'all' })
    expect(ops().agent_access).toBe('all')
    expect(assignee()).toBeNull()
  })

  const ask = () =>
    receiveEvents([{ ...at(5, 'request.created', { id: 'r1', to: 'u1', title: 'Ship it?', blocks: [{ type: 'approval', id: 'ok' }] }, 'OPS-1'), actor: 'a1' }])
  const question = () => useReplica.getState().view.requests['r1']!.state

  it('its questions are withdrawn at once, and stay so after Undo', () => {
    vi.spyOn(api, 'updateProjectAgents').mockResolvedValue({ events: [] })
    ask()
    const handle = pickAllowedAgent('p1', 'a1')!
    expect(question()).toBe('withdrawn')
    void handle.undo()
    expect(question()).toBe('withdrawn')
  })

  it('a pick the server refuses leaves the project and its issues as they were', async () => {
    vi.spyOn(api, 'updateProjectAgents').mockRejectedValue(new Error('no'))
    pickAllowedAgent('p1', 'a1')
    await vi.advanceTimersByTimeAsync(0)
    expect(ops().agent_access).toBe('all')
    expect(assignee()).toBe('a1')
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
    useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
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
    expect(send).toHaveBeenCalledWith('p1', { name: 'Billing', description: '' }, undefined)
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

  it('archiving shows at once, keeps the issues in the epic and sends the write before any toast', async () => {
    const send = vi.spyOn(api, 'updateEpic').mockResolvedValue({ events: [] })
    setEpicArchived('e1', true)
    expect(useReplica.getState().view.epics['e1']!.archived).toBe(true)
    expect(epicOf()).toBe('e1')
    expect(send).toHaveBeenCalledWith('e1', { archived: true })
  })

  it('Undo of an archive sends a real unarchive write and the epic is back in the lists', async () => {
    const send = vi.spyOn(api, 'updateEpic').mockResolvedValue({ events: [] })
    const undone = setEpicArchived('e1', true)!.undo()
    expect(useReplica.getState().view.epics['e1']!.archived).toBe(false)
    expect(await undone).toBe(true)
    expect(send).toHaveBeenLastCalledWith('e1', { archived: false })
  })

  it('archiving what is archived writes nothing', () => {
    const send = vi.spyOn(api, 'updateEpic').mockResolvedValue({ events: [] })
    expect(setEpicArchived('e1', false)).toBeNull()
    expect(send).not.toHaveBeenCalled()
  })

  it('assigning an issue to an epic is a plain issue update', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    await updateIssue('ZIR-1', { epic_id: null })
    expect(send).toHaveBeenCalledWith('ZIR-1', { epic_id: null })
  })
})

describe('setComplexity', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
  })
  const complexityOf = () => useReplica.getState().view.issues['ZIR-1']!.complexity

  it('shows the value at once, writes it, and Undo writes what it was before', async () => {
    const set: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'issue.updated', issue_key: 'ZIR-1', payload: { complexity: { from: null, to: 'deep' } } }
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [set] })
    const pending = setComplexity('ZIR-1', 'deep')
    expect(complexityOf()).toBe('deep')
    await pending
    receiveEvents([set])
    expect(send).toHaveBeenLastCalledWith('ZIR-1', { complexity: 'deep' })
    lastToast()!.undo!()
    expect(complexityOf()).toBeNull()
    await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-1', { complexity: null }))
  })

  it('writes nothing when the value does not change', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    expect(await setComplexity('ZIR-1', null)).toBe(true)
    expect(send).not.toHaveBeenCalled()
  })
})

describe('setDueDate', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
  })
  const dueOf = () => useReplica.getState().view.issues['ZIR-1']!.due_date

  it('shows the day at once, writes it, and Undo writes the day it was before', async () => {
    const set: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'issue.updated', issue_key: 'ZIR-1', payload: { due_date: { from: null, to: '2026-12-20' } } }
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [set] })
    const pending = setDueDate('ZIR-1', { day: '2026-12-20', time: null })
    expect(dueOf()).toBe('2026-12-20')
    await pending
    receiveEvents([set])
    expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date: '2026-12-20' })
    lastToast()!.undo!()
    expect(dueOf()).toBeNull()
    await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date: null }))
  })

  it('writes nothing when neither the day nor the time changes', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    expect(await setDueDate('ZIR-1', null)).toBe(true)
    expect(send).not.toHaveBeenCalled()
  })

  describe('with a time', () => {
    const home = process.env.TZ
    const MADRID = { due_date: '2026-12-24', due_time: '02:30', due_tz: 'Europe/Madrid', due_at: Date.parse('2026-12-24T01:30:00Z') }
    const fields = () => {
      const { due_date, due_time, due_tz, due_at } = useReplica.getState().view.issues['ZIR-1']!
      return { due_date, due_time, due_tz, due_at }
    }
    /** The issue as someone in Madrid left it, read in New York, where it is still Dec 23 at 20:30. */
    beforeEach(() => {
      process.env.TZ = 'America/New_York'
      const { base } = useReplica.getState()
      const timed = { ...base, issues: { ...base.issues, 'ZIR-1': { ...base.issues['ZIR-1']!, ...MADRID } } }
      useReplica.setState({ base: timed, view: timed })
    })
    afterEach(() => {
      if (home === undefined) delete process.env.TZ
      else process.env.TZ = home
    })
    /** The server's answer to a write: the event with every field that changed. */
    const answer = (to: Partial<typeof MADRID> | Record<string, unknown>) => {
      const before = fields() as Record<string, unknown>
      const payload = Object.fromEntries(Object.entries(to).map(([f, v]) => [f, { from: before[f], to: v }]))
      return { events: [{ seq: 2, at: 2_000, actor: 'u1', kind: 'issue.updated', issue_key: 'ZIR-1', payload } as LogEvent] }
    }

    it('moves the moment at once, in the zone of this device, and Undo gives back the zone it was set in', async () => {
      const moved = { due_date: '2026-12-26', due_time: '20:30', due_tz: 'America/New_York' }
      const at = Date.parse('2026-12-27T01:30:00Z')
      const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(answer({ ...moved, due_at: at }))
      const pending = setDueDate('ZIR-1', { day: '2026-12-26', time: '20:30' })
      expect(fields()).toEqual({ ...moved, due_at: at })
      await pending
      expect(send).toHaveBeenLastCalledWith('ZIR-1', moved)
      lastToast()!.undo!()
      expect(fields()).toEqual(MADRID)
      const { due_date, due_time, due_tz } = MADRID
      await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date, due_time, due_tz }))
    })

    it('leaves no time behind when only the day stays, or nothing', async () => {
      const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(answer({ due_time: null, due_tz: null, due_at: null }))
      const day = setDueDate('ZIR-1', { day: '2026-12-23', time: null })
      expect(fields()).toEqual({ due_date: '2026-12-23', due_time: null, due_tz: null, due_at: null })
      expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date: '2026-12-23', due_time: null })
      await day
      void setDueDate('ZIR-1', null)
      expect(fields()).toEqual({ due_date: null, due_time: null, due_tz: null, due_at: null })
      expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date: null })
    })

    it('knows its own local day and time as no change', async () => {
      const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
      expect(await setDueDate('ZIR-1', { day: '2026-12-23', time: '20:30' })).toBe(true)
      expect(send).not.toHaveBeenCalled()
    })
  })

  it('Undo of a first time takes only the time off', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    await setDueDate('ZIR-1', { day: '2026-12-20', time: null })
    const day: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'issue.updated', issue_key: 'ZIR-1', payload: { due_date: { from: null, to: '2026-12-20' } } }
    receiveEvents([day])
    const timed = { due_time: { from: null, to: '15:00' }, due_tz: { from: null, to: 'Europe/Madrid' }, due_at: { from: null, to: Date.parse('2026-12-20T14:00:00Z') } }
    send.mockResolvedValue({ events: [{ ...day, seq: 3, payload: timed }] })
    await setDueDate('ZIR-1', { day: '2026-12-20', time: '15:00' })
    lastToast()!.undo!()
    await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-1', { due_date: '2026-12-20', due_time: null }))
  })
})

describe('the picture of the signed-in person', () => {
  const OLD = 'data:image/webp;base64,T0xE'
  const NEW = 'data:image/webp;base64,TkVX'
  const picture = () => useReplica.getState().view.members.u1?.avatar_image ?? null

  beforeEach(() => {
    const joined: LogEvent = {
      seq: 1,
      at: 1,
      actor: 'u1',
      kind: 'member.joined',
      issue_key: null,
      payload: { id: 'u1', kind: 'human', name: 'Ana Ruiz', short: 'Ana', avatar: 'AR', email: 'a@x.test', role: 'Admin' },
    }
    const base = applyEvents(EMPTY_REPLICA, [joined])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
  })

  /** A server that answers with the event it wrote. */
  let seq = 100
  const serverWrites = () =>
    vi.spyOn(api, 'updateMember').mockImplementation(async (_id, body) => ({
      events: [{ seq: ++seq, at: seq, actor: 'u1', kind: 'member.updated', issue_key: null, payload: { id: 'u1', avatar_image: { to: body.avatar_image ?? '' } } }],
    }))

  it('shows the new picture at once and sends it', async () => {
    const send = serverWrites()
    expect(await setPicture(NEW)).toBeNull()
    expect(picture()).toBe(NEW)
    expect(send).toHaveBeenCalledWith('u1', { avatar_image: NEW })
  })

  it('does not write a picture that is already set', async () => {
    const send = vi.spyOn(api, 'updateMember').mockResolvedValue({ events: [] })
    useReplica.setState({ base: applyEvents(useReplica.getState().base, [{ seq: 2, at: 2, actor: 'u1', kind: 'member.updated', issue_key: null, payload: { id: 'u1', avatar_image: { to: OLD } } }]) })
    useReplica.setState((s) => ({ view: s.base }))
    expect(await setPicture(OLD)).toBeNull()
    expect(send).not.toHaveBeenCalled()
  })

  it('gives back the server refusal and leaves the picture as it was', async () => {
    vi.spyOn(api, 'updateMember').mockRejectedValue(new ApiError(422, 'unprocessable', 'avatar_image is too large'))
    expect(await setPicture(NEW)).toBe('avatar_image is too large')
    expect(picture()).toBeNull()
    expect(lastToast()).toBeNull()
  })

  it('removes at once and Undo sends the previous picture again', async () => {
    const send = serverWrites()
    useReplica.setState({ base: applyEvents(useReplica.getState().base, [{ seq: 2, at: 2, actor: 'u1', kind: 'member.updated', issue_key: null, payload: { id: 'u1', avatar_image: { to: OLD } } }]) })
    useReplica.setState((s) => ({ view: s.base }))
    expect(await removePicture()).toBeNull()
    expect(send).toHaveBeenLastCalledWith('u1', { avatar_image: null })
    expect(picture()).toBeNull()
    const toast = lastToast()!
    expect(toast.undo).toBeTypeOf('function')
    toast.undo!()
    expect(picture()).toBe(OLD)
    expect(send).toHaveBeenLastCalledWith('u1', { avatar_image: OLD })
  })
})

describe('moving into Waiting', () => {
  const comment: LogEvent = { seq: 3, at: 3_000, actor: 'u1', kind: 'comment.created', issue_key: 'ZIR-1', payload: { id: 'c1', body: 'The deploy, from ops', mentions: [], attachments: [] } }
  const moved: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'issue.updated', issue_key: 'ZIR-1', payload: { status: { from: 'todo', to: 'waiting' } } }
  const statusOf = () => useReplica.getState().view.issues['ZIR-1']!.status
  const asked = () => useWaitingAsk.getState().ask

  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
    dismissWaitingAsk()
  })
  afterEach(() => dismissWaitingAsk())

  it('a status change asks for the note first and sends nothing until it is given', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [moved, comment] })
    expect(await updateIssue('ZIR-1', { status: 'waiting' })).toBe(false)
    expect(send).not.toHaveBeenCalled()
    expect(statusOf()).toBe('todo')
    expect(asked()).toMatchObject({ key: 'ZIR-1' })

    await asked()!.send('The deploy, from ops')
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'waiting', note: 'The deploy, from ops' })
  })

  it('a board drop asks too, and sends the note with the move', async () => {
    const send = vi.spyOn(api, 'moveIssue').mockResolvedValue({ events: [moved, comment] } as never)
    expect(await moveIssue('ZIR-1', { status: 'waiting' })).toBe(false)
    expect(send).not.toHaveBeenCalled()
    expect(statusOf()).toBe('todo')

    await asked()!.send('The deploy, from ops')
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'waiting', note: 'The deploy, from ops' })
    expect(statusOf()).toBe('waiting')
  })

  it('Undo is a real move back to where it was, with no note', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [moved, comment] })
    await updateIssue('ZIR-1', { status: 'waiting', note: 'The deploy, from ops' })
    receiveEvents([moved, comment])
    send.mockClear()
    lastToast()!.undo!()
    expect(statusOf()).toBe('todo')
    await vi.waitFor(() => expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'todo' }))
  })

  it('leaving Waiting and a move to any other status ask for nothing', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    await updateIssue('ZIR-1', { status: 'in_review' })
    expect(asked()).toBeNull()
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'in_review' })

    const base = applyEvents(EMPTY_REPLICA, [created, moved])
    useReplica.setState({ base, view: base, overlays: [] })
    send.mockClear()
    await updateIssue('ZIR-1', { status: 'todo' })
    expect(asked()).toBeNull()
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'todo' })
  })

  it('an issue an agent owns is refused as owned, not asked about', async () => {
    const agent = { id: 'a1', kind: 'agent', name: 'Tenex', short: 'Tenex' } as Member
    const base = applyEvents({ ...EMPTY_REPLICA, members: { a1: agent } }, [created, { ...moved, payload: { assignee: { from: null, to: 'a1' } } }])
    useReplica.setState({ base, view: base, overlays: [] })
    const send = vi.spyOn(api, 'updateIssue')
    expect(await updateIssue('ZIR-1', { status: 'waiting' })).toBe(false)
    expect(asked()).toBeNull()
    expect(send).not.toHaveBeenCalled()
  })
})

describe('addComment', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => vi.useRealTimers())

  it('a reply is sent with the id it answers and shows at once as an answer to that comment and its author', async () => {
    const send = vi.spyOn(api, 'comment').mockResolvedValue({} as never)
    void addComment('ZIR-1', 'Left aligned', [], { id: 'c_1', author: 'a1' })
    expect(send).toHaveBeenCalledWith('ZIR-1', 'Left aligned', [], 'c_1', undefined)
    const shown = useReplica.getState().view.history['ZIR-1']!.filter((e) => e.kind === 'comment.created')
    expect(shown.map((e) => [e.payload.reply_to, e.payload.reply_to_author])).toEqual([['c_1', 'a1']])
    await vi.advanceTimersByTimeAsync(0)
  })

  it('a comment that answers nothing carries no reply fields', () => {
    const send = vi.spyOn(api, 'comment').mockResolvedValue({} as never)
    void addComment('ZIR-1', 'Just a note')
    expect(send).toHaveBeenCalledWith('ZIR-1', 'Just a note', [], undefined, undefined)
    const [shown] = useReplica.getState().view.history['ZIR-1']!.filter((e) => e.kind === 'comment.created')
    expect(shown!.payload).not.toHaveProperty('reply_to')
  })
})

describe('a repeated send, answered with the comment the server has already (law 40)', () => {
  const posted: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'comment.created', issue_key: 'ZIR-1', payload: { id: 'c_1', body: 'Once', mentions: [], idempotency_key: 'k1' } }
  const comments = () => (useReplica.getState().view.history['ZIR-1'] ?? []).filter((e) => e.kind === 'comment.created')

  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base: { ...base, seq: 1 }, view: base, held: [], overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    vi.spyOn(api, 'comment').mockResolvedValue({ events: [posted] })
  })

  it('shows once when the stream brought it first', async () => {
    receiveEvents([posted])
    await addComment('ZIR-1', 'Once', [], undefined, 'k1')
    expect(comments().map((c) => c.payload.id)).toEqual(['c_1'])
  })

  it('shows once when the stream brings it after the answer', async () => {
    await addComment('ZIR-1', 'Once', [], undefined, 'k1')
    // My own copy stands until the log brings the comment.
    expect(comments()).toHaveLength(1)
    receiveEvents([posted])
    expect(comments().map((c) => c.payload.id)).toEqual(['c_1'])
  })
})

describe('label writes', () => {
  const logged = (seq: number, actor: string, from: string[], to: string[]): LogEvent => ({ seq, at: seq * 1_000, actor, kind: 'issue.updated', issue_key: 'ZIR-1', payload: { labels: { from, to } } })
  const shown = () => useReplica.getState().view.issues['ZIR-1']!.labels
  const changes = () => (useReplica.getState().view.history['ZIR-1'] ?? []).filter((e) => e.kind === 'issue.updated').length

  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [created, logged(2, 'u1', [], ['docs'])])
    useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => vi.useRealTimers())

  /** A patch whose answer waits for the test. */
  function patch() {
    let answer!: (events: LogEvent[]) => void
    const sent = vi.spyOn(api, 'updateIssue').mockImplementation(() => new Promise((resolve) => (answer = (events) => resolve({ events }))))
    return { sent, answer: (...events: LogEvent[]) => answer(events) }
  }

  it('sends only the label that changed', async () => {
    const write = patch()
    void toggleLabel('ZIR-1', 'red')
    expect(write.sent).toHaveBeenLastCalledWith('ZIR-1', { add_labels: ['red'] })
    write.answer(logged(3, 'u1', ['docs'], ['docs', 'red']))
    await vi.advanceTimersByTimeAsync(0)
    void toggleLabel('ZIR-1', 'docs')
    expect(write.sent).toHaveBeenLastCalledWith('ZIR-1', { remove_labels: ['docs'] })
  })

  it('keeps the label someone else added while the write is on its way, and shows the write once', async () => {
    const write = patch()
    const done = toggleLabel('ZIR-1', 'red')
    expect(shown()).toEqual(['docs', 'red'])
    receiveEvents([logged(3, 'u2', ['docs'], ['blue', 'docs'])])
    expect(shown()).toEqual(['blue', 'docs', 'red'])
    receiveEvents([logged(4, 'u1', ['blue', 'docs'], ['blue', 'docs', 'red'])])
    expect(shown()).toEqual(['blue', 'docs', 'red'])
    expect(changes()).toBe(3)
    write.answer(logged(4, 'u1', ['blue', 'docs'], ['blue', 'docs', 'red']))
    await done
    expect(changes()).toBe(3)
  })

  it('does not take back what someone did to the label after the write was logged', () => {
    patch()
    void toggleLabel('ZIR-1', 'red')
    receiveEvents([logged(3, 'u1', ['docs'], ['docs', 'red']), logged(4, 'u2', ['docs', 'red'], ['docs'])])
    expect(shown()).toEqual(['docs'])
  })
})

describe('an older Undo of an issue that is gone', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
  })

  /** Each makes a change and hands back its Undo. */
  const changes: [string, () => Promise<() => void>][] = [
    ['a move to Waiting', async () => (await updateIssue('ZIR-1', { status: 'waiting', note: 'Waiting for the parts' }), lastToast()!.undo!)],
    ['a due date', async () => (await setDueDate('ZIR-1', { day: '2026-12-30', time: null }), lastToast()!.undo!)],
    ['a complexity', async () => (await setComplexity('ZIR-1', 'deep'), lastToast()!.undo!)],
    ['an unlinked pull request', async () => (await unlinkPullRequest('ZIR-1', 'https://github.com/acme/app/pull/1'), lastToast()!.undo!)],
    // Daily's Undo of a tick or a status.
    ['a status', async () => () => void putBack('ZIR-1', { status: 'in_progress' })],
    ['a closed parent', async () => (await confirmClose({ key: 'ZIR-1', status: 'done', close: [], stay: [] }), lastToast()!.undo!)],
  ]

  it.each(changes)('says so for %s, writes nothing, and leaves the Undo of the delete working', async (_, change) => {
    const update = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    const restore = vi.spyOn(api, 'restoreIssue').mockResolvedValue({ events: [] } as never)
    const undo = await change()
    const removal = deleteIssue('ZIR-1')!
    update.mockClear()

    undo()

    expect(lastToast()).toMatchObject({ message: 'ZIR-1 is deleted or moved, so this cannot be undone', icon: 'x' })
    expect(update).not.toHaveBeenCalled()
    const restored = removal.undo()
    expect(held()).toBe(true)
    receiveEvents([{ ...deleted, seq: useReplica.getState().base.seq + 1 }])
    expect(await restored).toBe(true)
    expect(restore).toHaveBeenCalledWith('ZIR-1')
  })
})
