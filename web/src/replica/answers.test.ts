/**
 * The answer of a write shows what it made, and moves nothing: the stream may still have to bring events
 * below it (ZIR-288).
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import { moveNow } from '../shell/move'
import { lastToast } from '../ui/toast.testkit'
import { createEpic, createIssue, createProject, deleteIssue, updateIssue } from './actions'
import { uploadFile } from './fileActions'
import * as idb from './idb'
import { createRecurrence } from './recurrenceActions'
import { applyEvents } from './reducer'
import { commit, localEvent, receiveEvents, TURN_LIMIT_MS, useReplica } from './store'
import { EMPTY_REPLICA, type LogEvent } from './types'

const event = (seq: number, kind: string, key: string | null, payload: object, actor = 'ane'): LogEvent => ({ seq, at: seq, actor, kind, issue_key: key, payload })
const made = (seq: number, number: number, title: string, actor = 'ane') =>
  event(seq, 'issue.created', `ZIR-${number}`, { project_id: 'p1', number, title, status: 'todo', labels: [], rank: 'V' }, actor)
const changed = (seq: number, number: number, payload: object, actor = 'jon') => event(seq, 'issue.updated', `ZIR-${number}`, payload, actor)
const retitled = (seq: number, number: number, to: string, actor = 'jon') => changed(seq, number, { title: { from: '', to } }, actor)

const project = event(1, 'project.created', null, { id: 'p1', key: 'ZIR', name: 'Zirkular' })
const first = made(2, 1, 'First')

const view = () => useReplica.getState().view
const title = (number: number) => view().issues[`ZIR-${number}`]?.title
const status = (number: number) => view().issues[`ZIR-${number}`]?.status
/** How often the issue's history says it was made. */
const creations = (number: number) => view().history[`ZIR-${number}`]!.filter((e) => e.kind === 'issue.created').length

/** A move waits its turn behind the writes of ZIR-1 that earlier cases left without an answer. */
const inTurnOfZir1 = async (moving: Promise<void>) => {
  await vi.advanceTimersByTimeAsync(TURN_LIMIT_MS)
  await moving
}

/** The next create answers with these events. */
const answers = (events: LogEvent[]) =>
  vi.spyOn(api, 'createIssue').mockResolvedValueOnce({ issue: { key: events[0]!.issue_key }, events } as never)
const create = (seq: number, number: number, titled: string) => {
  answers([made(seq, number, titled)])
  return createIssue({ project_id: 'p1', title: titled } as never)
}

beforeEach(() => {
  vi.useFakeTimers()
  const base = applyEvents(EMPTY_REPLICA, [project, first])
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'ane' } as Member })
})
afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('an issue created while the stream is behind', () => {
  it('does not hide what others did before it', async () => {
    await create(5, 4, 'Ane made this')
    receiveEvents([changed(3, 1, { status: { from: 'todo', to: 'done' } }), made(4, 3, 'Jon made this', 'jon')])
    expect(status(1)).toBe('done')
    expect(title(3)).toBe('Jon made this')
    expect(title(4)).toBe('Ane made this')
  })

  it('shows at once, and once when the stream brings it', async () => {
    await create(3, 2, 'Ane made this')
    expect(title(2)).toBe('Ane made this')
    receiveEvents([made(3, 2, 'Ane made this')])
    expect(title(2)).toBe('Ane made this')
    expect(creations(2)).toBe(1)
    expect(useReplica.getState().held).toEqual([])
  })

  it('is not changed back when the stream brings something newer', async () => {
    await create(3, 2, 'Ane made this')
    receiveEvents([made(3, 2, 'Ane made this'), retitled(4, 2, 'Jon renamed it')])
    expect(title(2)).toBe('Jon renamed it')
  })

  it('keeps both of two creates whose answers come back in reverse order', async () => {
    await create(4, 3, 'Second')
    await create(3, 2, 'First')
    expect([title(2), title(3)]).toEqual(['First', 'Second'])
    expect(view().projects.p1!.next_number).toBe(4)
  })

  it('is not in the saved cache, which resumes before it', async () => {
    const saved = vi.spyOn(idb, 'saveCache').mockResolvedValue()
    await create(5, 4, 'Ane made this')
    receiveEvents([made(3, 2, 'Jon made this', 'jon')])
    await vi.advanceTimersByTimeAsync(1_000)
    const cached = saved.mock.lastCall![0].replica
    expect(cached.seq).toBe(3)
    expect(Object.keys(cached.issues)).toEqual(['ZIR-1', 'ZIR-2'])
  })

  it('stays on screen however long the stream takes', async () => {
    await create(3, 2, 'Ane made this')
    await vi.advanceTimersByTimeAsync(60_000)
    expect(title(2)).toBe('Ane made this')
  })

  it('takes a change before the stream has it', async () => {
    await create(3, 2, 'Ane made this')
    const set = changed(4, 2, { status: { from: 'todo', to: 'in_progress' } }, 'ane')
    vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [set] })
    await updateIssue('ZIR-2', { status: 'in_progress' })
    expect(status(2)).toBe('in_progress')
    receiveEvents([made(3, 2, 'Ane made this'), set])
    expect(status(2)).toBe('in_progress')
    expect(useReplica.getState().overlays).toEqual([])
  })

  it('stays deleted while the stream catches up', async () => {
    await create(3, 2, 'Ane made this')
    vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    deleteIssue('ZIR-2')
    await vi.advanceTimersByTimeAsync(1_000)
    expect(title(2)).toBeUndefined()
    receiveEvents([made(3, 2, 'Ane made this')])
    await vi.advanceTimersByTimeAsync(0)
    expect(title(2)).toBeUndefined()
    receiveEvents([event(4, 'issue.deleted', 'ZIR-2', {})])
    await vi.advanceTimersByTimeAsync(0)
    expect(title(2)).toBeUndefined()
    expect(useReplica.getState().overlays).toEqual([])
  })
})

describe('writes still in flight', () => {
  const to = (status: string) => localEvent('ane', 'issue.updated', 'ZIR-1', { status: { from: 'todo', to: status } })
  const never = () => new Promise<never>(() => {})

  it('are not settled by the answer of a later create', async () => {
    await commit([to('done')], () => Promise.resolve({ events: [changed(3, 1, { status: { from: 'todo', to: 'done' } }, 'ane')] }))
    await create(4, 2, 'Ane made this')
    expect(status(1)).toBe('done')
  })

  it('are not taken as delivered by an answer that came before they were sent', async () => {
    answers([made(3, 2, 'New'), changed(4, 1, { status: { from: 'todo', to: 'done' } }, 'ane')])
    await createIssue({ project_id: 'p1', title: 'New' } as never)
    void commit([to('todo')], never)
    void commit([to('done')], never)
    expect(status(1)).toBe('done')
  })
})

describe('the other writes that answer with events', () => {
  const answered = <T,>(events: LogEvent[], rest: T) => ({ events, ...rest }) as never
  const moves = (events: LogEvent[]) => {
    const moved = { issues: [{ from: 'ZIR-1', to: 'OPS-1' }] }
    vi.spyOn(api, 'moveToProject').mockResolvedValue(answered(events, { issue: { key: 'OPS-1' }, moved }))
  }
  const writes: [string, () => Promise<unknown>][] = [
    ['a new project', () => {
      vi.spyOn(api, 'createProject').mockResolvedValue(answered([event(9, 'project.created', null, { id: 'p2', key: 'OPS', name: 'Ops' })], { project: { id: 'p2' } }))
      return createProject('Ops', 'OPS')
    }],
    ['a new epic', () => {
      vi.spyOn(api, 'createEpic').mockResolvedValue(answered([event(9, 'epic.created', null, { id: 'e1', project_id: 'p1', name: 'Sync' })], { epic: { id: 'e1' } }))
      return createEpic('p1', 'Sync')
    }],
    ['a move to another project', () => {
      moves([event(9, 'issue.deleted', 'ZIR-1', {})])
      return inTurnOfZir1(moveNow('ZIR-1', 'p2'))
    }],
    ['the Undo of a move', async () => {
      moves([])
      vi.spyOn(api, 'restoreIssue').mockResolvedValue(answered([event(9, 'issue.deleted', 'OPS-1', {})], {}))
      await inTurnOfZir1(moveNow('ZIR-1', 'p2'))
      lastToast()!.undo!()
      await vi.advanceTimersByTimeAsync(0)
    }],
    ['an upload', () => {
      const file = { id: 'f1', issue_key: 'ZIR-1', name: 'a.txt', size: 1, type: 'text/plain', sha256: 'x', by: 'ane', at: 9 }
      vi.spyOn(api, 'uploadFile').mockResolvedValue(answered([event(9, 'file.added', 'ZIR-1', file)], { file }))
      return uploadFile('ZIR-1', new File(['a'], 'a.txt'))
    }],
    ['a new recurrence', () => {
      const recurrence = { id: 'c1', project_id: 'p1', template: { title: 'Weekly' } }
      vi.spyOn(api, 'createRecurrence').mockResolvedValue(answered([event(9, 'recurrence.created', null, recurrence)], { recurrence }))
      return createRecurrence('p1', {} as never)
    }],
  ]

  it.each(writes)('%s leaves the cursor where the stream left it', async (_, write) => {
    await write()
    expect(useReplica.getState().held.map((e) => e.seq)).toEqual([9])
    expect(useReplica.getState().base.seq).toBe(2)
  })
})

describe('a create sent again, answered with what the first one wrote (law 40)', () => {
  const answered = <T,>(events: LogEvent[], rest: T) => ({ events, ...rest }) as never
  const file = { id: 'f1', issue_key: 'ZIR-1', name: 'a.txt', size: 1, type: 'text/plain', sha256: 'x', by: 'ane', at: 3 }
  const epic = { id: 'e1', project_id: 'p1', name: 'Sync' }

  type Repeat = { write: () => Promise<unknown>; original: LogEvent; later: LogEvent; shows: () => unknown; once: unknown }
  const repeats: [string, () => Repeat][] = [
    ['an issue', () => {
      const original = made(3, 2, 'Second')
      answers([original])
      return {
        original,
        later: retitled(4, 2, 'Renamed since'),
        write: () => createIssue({ project_id: 'p1', title: 'Second' } as never),
        shows: () => [title(2), creations(2)],
        once: ['Renamed since', 1],
      }
    }],
    ['a file', () => {
      const original = event(3, 'file.added', 'ZIR-1', file)
      vi.spyOn(api, 'uploadFile').mockResolvedValue(answered([original], { file }))
      return {
        original,
        later: event(4, 'file.removed', 'ZIR-1', { id: 'f1', name: 'a.txt' }),
        write: () => uploadFile('ZIR-1', new File(['a'], 'a.txt')),
        shows: () => view().history['ZIR-1']!.filter((e) => e.kind === 'file.added').length + Object.keys(view().files).length,
        once: 1,
      }
    }],
    ['an epic', () => {
      const original = event(3, 'epic.created', null, epic)
      vi.spyOn(api, 'createEpic').mockResolvedValue(answered([original], { epic }))
      return {
        original,
        later: event(4, 'epic.updated', null, { id: 'e1', name: { from: 'Sync', to: 'Renamed since' } }),
        write: () => createEpic('p1', 'Sync'),
        shows: () => [Object.keys(view().epics).length, view().epics['e1']?.name],
        once: [1, 'Renamed since'],
      }
    }],
  ]

  it.each(repeats)('%s shows once and keeps what came after, when the stream was first', async (_, repeat) => {
    const { write, original, later, shows, once } = repeat()
    receiveEvents([original, later])
    await write()
    expect(shows()).toEqual(once)
  })

  it.each(repeats)('%s shows once and keeps what came after, when the answer was first', async (_, repeat) => {
    const { write, original, later, shows, once } = repeat()
    await write()
    receiveEvents([original, later])
    expect(shows()).toEqual(once)
  })
})

describe('the labels of a create sent again', () => {
  it('do not stop it when the first send made them', async () => {
    vi.spyOn(api, 'createLabel').mockRejectedValue(new ApiError(409, 'conflict', 'label bug already exists'))
    const send = answers([made(3, 2, 'Second')])
    expect(await createIssue({ project_id: 'p1', title: 'Second', labels: ['bug'] } as never)).toBe('ZIR-2')
    expect(send).toHaveBeenCalled()
  })
})
