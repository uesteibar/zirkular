import { afterEach, describe, expect, it, vi } from 'vitest'
import * as idb from './idb'
import { KIND } from './reducer'
import { onLogEvents, receiveEvents } from './store'
import type { LogEvent } from './types'

const marked: LogEvent = { seq: 3, at: 1, actor: 'u1', kind: KIND.inboxMarked, issue_key: null, payload: { marks: [] } }

afterEach(() => vi.useRealTimers())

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

describe('onLogEvents', () => {
  it('hands the log’s events to a follower until it stops following', () => {
    const follower = vi.fn()
    const stop = onLogEvents(follower)
    receiveEvents([marked])
    expect(follower).toHaveBeenCalledWith([marked])
    stop()
    receiveEvents([{ ...marked, seq: 4 }])
    expect(follower).toHaveBeenCalledTimes(1)
  })
})
