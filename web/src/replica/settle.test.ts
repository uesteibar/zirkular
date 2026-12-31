/**
 * A write the server accepted stays on screen until the log has it: nothing but the log takes it away (ZIR-293).
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import * as workspaces from '../shell/workspaces'
import { holdToasts, resetToasts, showUndo } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { answerRequest, answerToast, createIssue, deleteEpic, deleteIssue, togglePause, updateIssue } from './actions'
import { linkIssues, unlinkIssues } from './linkActions'
import { applyEvents } from './reducer'
import { receiveEvents, startReplica, stopReplica, useReplica } from './store'
import { EMPTY_REPLICA, type LogEvent, type Snapshot } from './types'

const A_MINUTE = 60_000
const ME = 'ane'
const KEY = 'ZIR-1'

const event = (seq: number, kind: string, key: string | null, payload: object, actor = ME): LogEvent => ({ seq, at: seq * 1_000, actor, kind, issue_key: key, payload })
const made = (seq: number, number: number, fields: object = {}) =>
  event(seq, 'issue.created', `ZIR-${number}`, { project_id: 'p1', number, title: `Issue ${number}`, description: '', status: 'todo', labels: [], rank: `V${number}`, ...fields })
const changed = (seq: number, payload: object, actor = ME, key = KEY) => event(seq, 'issue.updated', key, payload, actor)
const deleted = (seq: number, actor = ME, key = KEY) => event(seq, 'issue.deleted', key, {}, actor)
const restored = (seq: number, actor = ME) => event(seq, 'issue.restored', KEY, { issue: { ...useReplica.getState().base.issues[KEY], ...issue }, requests: [], links: [], mentions: [] }, actor)
const asked = event(4, 'request.created', KEY, { id: 'q1', to: ME, title: 'Which one?', blocks: [{ type: 'free_text', id: 'free_text' }] }, 'scout')
const answered = (seq: number, actor = ME) => event(seq, 'request.answered', KEY, { id: 'q1', values: ANSWER.values }, actor)
const ANSWER = { values: { free_text: { type: 'free_text' as const, text: 'The first' } } }

const log = [event(1, 'project.created', null, { id: 'p1', key: 'ZIR', name: 'Acme' }), made(2, 1), made(3, 2), asked]
const issue = applyEvents(EMPTY_REPLICA, log).issues[KEY]!

const view = () => useReplica.getState().view
const shown = () => !!view().issues[KEY]
const status = (key = KEY) => view().issues[key]?.status
const decision = () => view().requests.q1!.state
const overlays = () => useReplica.getState().overlays
const minute = () => vi.advanceTimersByTimeAsync(A_MINUTE)
const answersSoon = () => vi.advanceTimersByTimeAsync(0)

/** The next PATCH answers that nothing changed, with the issue as the server has it. */
const answersNothing = (has: object) => vi.spyOn(api, 'updateIssue').mockResolvedValueOnce({ events: [], issue: { ...issue, ...has } } as never)

beforeEach(() => {
  vi.useFakeTimers()
  const base = applyEvents(EMPTY_REPLICA, log)
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: ME } as Member })
})
afterEach(() => {
  stopReplica()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('with no word from the stream for a minute', () => {
  it('a status change stays', async () => {
    vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [changed(5, { status: { from: 'todo', to: 'done' } })] })
    await updateIssue(KEY, { status: 'done' })
    await minute()
    expect(status()).toBe('done')
  })

  it('a deleted issue stays away', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    deleteIssue(KEY)
    await minute()
    expect(shown()).toBe(false)
  })

  it('an answered decision stays answered', async () => {
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 1 })
    vi.spyOn(api, 'issue').mockResolvedValue({ requests: [{ id: 'q1', state: 'answered' }], history: [] } as never)
    answerRequest('q1', ANSWER)
    await minute()
    expect(decision()).toBe('answered')
  })

  it.each([
    ['a status change', async () => {
      vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [changed(6, { status: { from: 'todo', to: 'done' } }, ME, 'ZIR-3')] })
      await updateIssue('ZIR-3', { status: 'done' })
    }, 'done'],
    ['a delete', async () => {
      vi.spyOn(api, 'deleteIssue').mockResolvedValue()
      deleteIssue('ZIR-3')
    }, undefined],
  ])('%s of an issue made a moment ago stays', async (_, write, expected) => {
    vi.spyOn(api, 'createIssue').mockResolvedValue({ issue: { key: 'ZIR-3' }, events: [made(5, 3)] } as never)
    await createIssue({ project_id: 'p1', title: 'Issue 3' } as never)
    await write()
    await minute()
    expect(status('ZIR-3')).toBe(expected)
  })

  it('the Undo of a delete goes out and brings the issue back', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    const restore = vi.spyOn(api, 'restoreIssue').mockResolvedValue({ events: [restored(6)] } as never)
    const undone = deleteIssue(KEY)!.undo()
    await answersSoon()
    expect(restore).toHaveBeenCalledWith(KEY)
    expect(await undone).toBe(true)
    await minute()
    expect(shown()).toBe(true)
  })
})

describe('a delete', () => {
  it('that someone takes back in the same batch shows the issue at once', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    deleteIssue(KEY)
    await answersSoon()
    receiveEvents([deleted(5), restored(6, 'jon')])
    expect(shown()).toBe(true)
    expect(overlays()).toEqual([])
  })

  it('whose Undo names no event keeps the issue on screen while the stream brings one and then the other', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    vi.spyOn(api, 'restoreIssue').mockResolvedValue({ events: [] } as never)
    await deleteIssue(KEY)!.undo()
    await minute()
    expect(shown()).toBe(true)
    receiveEvents([deleted(5)])
    expect(shown()).toBe(true)
    receiveEvents([restored(6)])
    expect(shown()).toBe(true)
    expect(overlays()).toEqual([])
  })

  it('that someone takes back before its own answer is in shows the issue at once', async () => {
    let answer!: () => void
    vi.spyOn(api, 'deleteIssue').mockReturnValue(new Promise((resolve) => (answer = resolve)))
    deleteIssue(KEY)
    receiveEvents([deleted(5)])
    expect(shown()).toBe(false)
    receiveEvents([restored(6, 'jon')])
    expect(shown()).toBe(true)
    answer()
    await answersSoon()
    expect(shown()).toBe(true)
    expect(overlays()).toEqual([])
  })

  it('made again after its Undo is not taken for the first one', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    vi.spyOn(api, 'restoreIssue').mockResolvedValue({ events: [restored(6)] } as never)
    void deleteIssue(KEY)!.undo()
    await answersSoon()
    deleteIssue(KEY)
    await answersSoon()
    const seen = [[deleted(5)], [restored(6)], [deleted(7)]].map((batch) => {
      receiveEvents(batch)
      return shown()
    })
    expect(seen).toEqual([false, false, false])
    expect(overlays()).toEqual([])
  })

  it('is not over because someone else deleted it first and it came back', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    deleteIssue(KEY)
    await answersSoon()
    receiveEvents([deleted(5, 'jon'), restored(6, 'jon')])
    expect(shown()).toBe(false)
    receiveEvents([deleted(7)])
    expect(overlays()).toEqual([])
  })

  it.each([
    ['is over when the stream brings that one', [[deleted(5, 'jon')]], false],
    ['shows the issue that came back in the same batch', [[deleted(5, 'jon'), restored(6, 'jon')]], true],
  ])('that someone else made first %s', async (_, batches, expected) => {
    vi.spyOn(api, 'deleteIssue').mockRejectedValue(new ApiError(404, 'not_found', 'issue ZIR-1 not found'))
    deleteIssue(KEY)
    await answersSoon()
    expect(shown()).toBe(false)
    for (const batch of batches) receiveEvents(batch)
    expect(shown()).toBe(expected)
    expect(overlays()).toEqual([])
  })

  it('of an epic keeps its issues out of it until the log has it all', async () => {
    receiveEvents([event(5, 'epic.created', null, { id: 'e1', project_id: 'p1', name: 'Launch' }), changed(6, { epic: { from: null, to: 'e1' } })])
    vi.spyOn(api, 'deleteEpic').mockResolvedValue()
    deleteEpic('e1')
    await minute()
    expect([view().epics.e1, view().issues[KEY]!.epic_id]).toEqual([undefined, null])
    receiveEvents([changed(7, { epic: { from: 'e1', to: null } })])
    expect(view().epics.e1).toBeUndefined()
    receiveEvents([event(8, 'epic.deleted', null, { id: 'e1' })])
    expect([view().epics.e1, view().issues[KEY]!.epic_id]).toEqual([undefined, null])
    expect(overlays()).toEqual([])
  })
})

describe('a held answer', () => {
  const held = () => vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 1 })
  const serverSays = (state: string) => ({ requests: [{ id: 'q1', state }], history: [] }) as never

  it('withdrawn on another device is pending again', async () => {
    held()
    vi.spyOn(api, 'issue').mockResolvedValue(serverSays('pending'))
    answerRequest('q1', ANSWER)
    await minute()
    expect(decision()).toBe('pending')
    expect(overlays()).toEqual([])
  })

  it('takes its message along when it goes, even from a held stack', async () => {
    resetToasts()
    held()
    vi.spyOn(api, 'issue').mockResolvedValue(serverSays('pending'))
    const sent = answerRequest('q1', ANSWER)!
    showUndo('Sent to scout: The first', 'check', sent, answerToast('q1'))
    holdToasts('pointer', true)
    await minute()
    expect(decision()).toBe('pending')
    expect(lastToast()).toBeNull()
  })

  it('stays when the server says pending only once: the log was late', async () => {
    held()
    const read = vi.spyOn(api, 'issue').mockResolvedValueOnce(serverSays('pending')).mockResolvedValue(serverSays('answered'))
    answerRequest('q1', ANSWER)
    await vi.advanceTimersByTimeAsync(10_000)
    expect(read).toHaveBeenCalledTimes(1)
    expect(decision()).toBe('answered')
    await minute()
    expect(read).toHaveBeenCalledTimes(2)
    expect(decision()).toBe('answered')
  })

  it('is not asked about while the server still holds it', async () => {
    held()
    const read = vi.spyOn(api, 'issue').mockResolvedValue(serverSays('pending'))
    answerRequest('q1', ANSWER)
    await vi.advanceTimersByTimeAsync(7_000)
    expect(read).not.toHaveBeenCalled()
    expect(decision()).toBe('answered')
  })

  it('stays when the server cannot be asked, and is asked about again', async () => {
    held()
    const read = vi.spyOn(api, 'issue').mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValue(serverSays('answered'))
    answerRequest('q1', ANSWER)
    await minute()
    await minute()
    expect(read).toHaveBeenCalledTimes(2)
    expect(decision()).toBe('answered')
  })

  it('is over when the log has it, even if it was taken back in the same batch', async () => {
    held()
    answerRequest('q1', ANSWER)
    await answersSoon()
    receiveEvents([answered(5), event(6, 'request.reopened', KEY, { id: 'q1' })])
    expect(decision()).toBe('pending')
    expect(overlays()).toEqual([])
  })

  it('gives way when someone else answered first', async () => {
    held()
    answerRequest('q1', ANSWER)
    await answersSoon()
    receiveEvents([answered(5, 'jon')])
    expect(view().requests.q1!.answer!.by).toBe('jon')
    expect(overlays()).toEqual([])
  })
})

describe('a write that found it done already', () => {
  it('keeps the status until the stream brings the one who set it first', async () => {
    answersNothing({ status: 'done' })
    await updateIssue(KEY, { status: 'done' })
    await minute()
    expect(status()).toBe('done')
    receiveEvents([changed(5, { status: { from: 'todo', to: 'done' } }, 'jon')])
    expect(status()).toBe('done')
    expect(overlays()).toEqual([])
  })

  it('gives way when the status moved on in the same batch', async () => {
    answersNothing({ status: 'done' })
    await updateIssue(KEY, { status: 'done' })
    receiveEvents([changed(5, { status: { from: 'todo', to: 'done' } }, 'jon'), changed(6, { status: { from: 'done', to: 'in_review' } }, 'jon')])
    expect(status()).toBe('in_review')
    expect(overlays()).toEqual([])
  })

  it('keeps a label that is there in another spelling, and shows it once', async () => {
    answersNothing({ labels: ['Urgent'] })
    await updateIssue(KEY, { add_labels: ['urgent'] })
    await minute()
    expect(view().issues[KEY]!.labels).toEqual(['urgent'])
    receiveEvents([changed(5, { labels: { from: [], to: ['Urgent'] } }, 'jon')])
    expect(view().issues[KEY]!.labels).toEqual(['Urgent'])
    expect(overlays()).toEqual([])
  })

  it('does not wait for a text the server has trimmed to what it was', async () => {
    answersNothing({ title: 'Issue 1' })
    await updateIssue(KEY, { title: 'Issue 1 ' })
    expect(view().issues[KEY]!.title).toBe('Issue 1')
    expect(overlays()).toEqual([])
  })

  it('keeps a link, and a link taken away, until the stream brings them', async () => {
    const link = { kind: 'relates' as const, from: 'ZIR-2', to: KEY }
    answersNothing({})
    await linkIssues('relates', KEY, 'ZIR-2')
    await minute()
    expect(view().links).toHaveLength(1)
    receiveEvents([event(5, 'issue.linked', 'ZIR-2', link, 'jon')])
    expect([view().links, overlays()]).toEqual([[link], []])

    answersNothing({})
    await unlinkIssues(link)
    await minute()
    expect(view().links).toEqual([])
    receiveEvents([event(6, 'issue.unlinked', 'ZIR-2', link, 'jon')])
    expect([view().links, overlays()]).toEqual([[], []])
  })

  it('keeps a pause until the stream brings the one who paused first', async () => {
    vi.spyOn(api, 'pause').mockResolvedValue({ issue: { ...issue, paused_by: 'jon' }, events: [] })
    await togglePause(KEY)
    await minute()
    expect(view().issues[KEY]!.paused_by).toBe(ME)
    receiveEvents([event(5, 'issue.paused', KEY, {}, 'jon')])
    expect(view().issues[KEY]!.paused_by).toBe('jon')
    expect(overlays()).toEqual([])
  })
})

describe('a snapshot read again', () => {
  const joined = event(9, 'workspace.member_added', null, { id: 'w1', member: 'eve' }, 'jon')
  const snapshot = (seq: number, state: 'pending' | 'answered' = 'pending', issues = [issue]) =>
    ({ seq, members: [{ id: ME, revoked_at: null }], projects: [], epics: [], labels: [], issues, requests: [{ id: 'q1', issue_key: KEY, state, blocks: [] }] }) as unknown as Snapshot

  /** Opens a workspace; what `write` does is followed by an event that has the snapshot read again. */
  async function reloadAfter(write: () => void, again: Snapshot) {
    const home = { id: 'w1', slug: 'home', name: 'Acme', role: 'owner', owners: [ME] } as never
    vi.stubGlobal('EventSource', class { close() {} addEventListener() {} })
    vi.spyOn(workspaces, 'refreshWorkspaces').mockResolvedValue(undefined as never)
    workspaces.useWorkspaces.setState({ list: [home], open: null, former: {} })
    workspaces.openWorkspace(home)
    const read = vi.spyOn(api, 'snapshot').mockResolvedValueOnce(snapshot(8)).mockResolvedValue(again)
    await startReplica(ME, 'w1', () => {})
    write()
    await answersSoon()
    receiveEvents([{ ...joined, workspace: 'home' }])
    await answersSoon()
    expect(read).toHaveBeenCalledTimes(2)
  }

  it('settles a delete the server had accepted: what it shows is newer', async () => {
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    await reloadAfter(() => deleteIssue(KEY), snapshot(12))
    expect(shown()).toBe(true)
    expect(overlays()).toEqual([])
  })

  it('leaves an answer the server still holds, which it calls pending', async () => {
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 1 })
    await reloadAfter(() => answerRequest('q1', ANSWER), snapshot(12))
    expect(decision()).toBe('answered')
  })
})
