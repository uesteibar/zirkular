import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { followLog, SETTLE_MS } from './sync'

class Source {
  static last: Source
  static opened = 0
  closed = false
  onopen?: () => void
  onmessage?: (m: { data: string }) => void
  onerror?: () => void
  constructor() {
    Source.last = this
    Source.opened++
  }
  close() {
    this.closed = true
  }
  addEventListener() {}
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
    stop = followLog({ seq: () => 0, onEvents: () => {}, onActivities: () => {}, onLive: () => {}, onCaughtUp: (c) => states.push(c), onDropped: () => {} })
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

describe('the line of the browser', () => {
  const live: boolean[] = []
  let line: EventTarget
  let stop: () => void
  beforeEach(() => {
    vi.useFakeTimers()
    line = new EventTarget()
    vi.stubGlobal('window', line)
    vi.stubGlobal('EventSource', Source)
    live.length = 0
    Source.opened = 0
    stop = followLog({ seq: () => 0, onEvents: () => {}, onActivities: () => {}, onLive: (l) => live.push(l), onCaughtUp: () => {}, onDropped: () => {} })
  })
  afterEach(() => {
    stop()
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })
  const says = (event: 'online' | 'offline') => line.dispatchEvent(new Event(event))

  it('drops a stream that stays open when the line is gone', () => {
    Source.last.onopen!()
    const open = Source.last
    says('offline')
    expect(open.closed).toBe(true)
    expect(live).toEqual([true, false])
  })

  it('connects at once when the line is back, without waiting for the next try', () => {
    for (let i = 0; i < 5; i++) {
      Source.last.onerror!()
      vi.runOnlyPendingTimers()
    }
    Source.last.onerror!()
    const before = Source.opened
    says('online')
    expect(Source.opened).toBe(before + 1)
    Source.last.onopen!()
    vi.advanceTimersByTime(60_000)
    expect(Source.opened).toBe(before + 1)
  })

  it('leaves an open stream alone', () => {
    Source.last.onopen!()
    says('online')
    expect(Source.opened).toBe(1)
  })

  it('is not listened to after the stream is stopped', () => {
    stop()
    says('online')
    says('offline')
    expect(Source.opened).toBe(1)
  })
})
