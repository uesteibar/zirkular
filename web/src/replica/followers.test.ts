import { afterEach, describe, expect, it, vi } from 'vitest'
import * as idb from './idb'
import { KIND } from './reducer'
import { onLogEvents, receiveEvents, useReplica } from './store'
import type { LogEvent } from './types'

const marked: LogEvent = { seq: 3, at: 1, actor: 'u1', kind: KIND.inboxMarked, issue_key: null, payload: { marks: [] } }

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('an Inbox mark on my own stream', () => {
  it('is cached past: the replica keeps nothing of it, so no snapshot is needed', async () => {
    vi.useFakeTimers()
    const saved = vi.spyOn(idb, 'saveCache').mockResolvedValue()
    const cleared = vi.spyOn(idb, 'clearCache').mockResolvedValue()
    receiveEvents([marked])
    await vi.advanceTimersByTimeAsync(1_000)
    expect(saved).toHaveBeenCalled()
    expect(cleared).not.toHaveBeenCalled()
  })
})

describe('a settled text edit on a stream', () => {
  it('is cached past, changes nothing the replica holds, and advances its seq', async () => {
    vi.useFakeTimers()
    const saved = vi.spyOn(idb, 'saveCache').mockResolvedValue()
    const cleared = vi.spyOn(idb, 'clearCache').mockResolvedValue()
    const opened: LogEvent = {
      seq: 100,
      at: 1,
      actor: 'u1',
      kind: KIND.issueCreated,
      issue_key: 'ZIR-1',
      payload: { project_id: 'p1', number: 1, title: 'First', description: 'See ZIR-2', status: 'todo', rank: 'V' },
    }
    const asked: LogEvent = {
      seq: 101,
      at: 1,
      actor: 'u1',
      kind: KIND.requestCreated,
      issue_key: 'ZIR-1',
      payload: { id: 'r1', to: 'u2', title: 'OK?', blocks: [{ type: 'approval', id: 'approval' }] },
    }
    receiveEvents([opened, asked])
    const before = useReplica.getState().base
    expect(before.issues['ZIR-1']).toBeDefined()
    expect(before.mentions).toHaveLength(1)
    expect(before.requests.r1).toBeDefined()
    const settled: LogEvent = {
      seq: 102,
      at: 2,
      actor: 'u1',
      kind: KIND.issueTextSettled,
      issue_key: 'ZIR-1',
      payload: { field: 'description', through: 101, mentions: [], owners: [] },
    }
    receiveEvents([settled])
    const after = useReplica.getState().base
    expect(after.seq).toBe(settled.seq)
    expect(after.issues).toEqual(before.issues)
    expect(after.mentions).toEqual(before.mentions)
    expect(after.requests).toEqual(before.requests)
    await vi.advanceTimersByTimeAsync(1_000)
    expect(saved).toHaveBeenCalled()
    expect(cleared).not.toHaveBeenCalled()
  })
})

describe('onLogEvents', () => {
  it('hands the log’s events to a follower until it stops following', () => {
    const follower = vi.fn()
    const stop = onLogEvents(follower)
    receiveEvents([marked])
    expect(follower).toHaveBeenCalledWith([marked], [marked])
    stop()
    receiveEvents([{ ...marked, seq: 4 }])
    expect(follower).toHaveBeenCalledTimes(1)
  })
})
