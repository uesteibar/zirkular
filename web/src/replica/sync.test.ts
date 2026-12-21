import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { followLog, SETTLE_MS } from './sync'

class Source {
  static last: Source
  onopen?: () => void
  onmessage?: (m: { data: string }) => void
  onerror?: () => void
  constructor() {
    Source.last = this
  }
  close() {}
  event(seq: number) {
    this.onmessage?.({ data: JSON.stringify({ seq }) })
  }
}

describe('catching up with the log', () => {
  const states: boolean[] = []
  let stop: () => void
  beforeEach(() => {
    vi.useFakeTimers()
    vi.stubGlobal('EventSource', Source)
    states.length = 0
    stop = followLog({ seq: () => 0, onEvents: () => {}, onLive: () => {}, onCaughtUp: (c) => states.push(c), onDropped: () => {} })
  })
  afterEach(() => {
    stop()
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('is caught up once the open stream has gone quiet, not as it opens', () => {
    Source.last.onopen!()
    vi.advanceTimersByTime(SETTLE_MS - 1)
    Source.last.event(1)
    vi.advanceTimersByTime(SETTLE_MS - 1)
    expect(states).toEqual([])
    vi.advanceTimersByTime(1)
    expect(states).toEqual([true])
  })

  it('stays caught up as later events arrive, and no longer is after a drop', () => {
    Source.last.onopen!()
    vi.advanceTimersByTime(SETTLE_MS)
    Source.last.event(1)
    vi.advanceTimersByTime(SETTLE_MS)
    Source.last.onerror!()
    expect(states).toEqual([true, false])
  })

  it('does not settle on a stream that dropped while replaying', () => {
    Source.last.onopen!()
    Source.last.onerror!()
    vi.advanceTimersByTime(SETTLE_MS)
    expect(states).not.toContain(true)
  })
})
