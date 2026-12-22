import { describe, expect, it, vi } from 'vitest'
import { expiresIn, rel, relLong, shortDate, subscribeClock } from './time'

const NOW = 10_000_000_000
const ago = (ms: number) => NOW - ms
const MIN = 60_000

describe('rel', () => {
  it.each([
    [0, 'now'],
    [30_000, 'now'],
    [5 * MIN, '5m'],
    [59 * MIN, '59m'],
    [60 * MIN, '1h'],
    [23 * 60 * MIN, '23h'],
    [24 * 60 * MIN, '1d'],
    [6 * 24 * 60 * MIN, '6d'],
    [7 * 24 * 60 * MIN, '1w'],
    [15 * 24 * 60 * MIN, '2w'],
  ])('%i ms ago reads %s', (ms, text) => expect(rel(ago(ms), NOW)).toBe(text))

  it('never reads negative when a clock runs ahead', () => expect(rel(NOW + 5 * MIN, NOW)).toBe('now'))
})

describe('relLong', () => {
  it('says just now for a fresh time and ago for the rest', () => {
    expect(relLong(ago(10_000), NOW)).toBe('just now')
    expect(relLong(ago(3 * 60 * MIN), NOW)).toBe('3h ago')
  })
})

describe('expiresIn', () => {
  const DAY = 24 * 60 * MIN
  it.each([
    [7 * DAY, 'in 7 days'],
    [7 * DAY - MIN, 'in 7 days'],
    [DAY, 'in 1 day'],
    [5 * 60 * MIN, 'in 5 hours'],
    [60 * MIN, 'in 1 hour'],
    [10 * MIN, 'in 10 minutes'],
    [20_000, 'in under a minute'],
    [0, 'now'],
    [-MIN, 'now'],
  ])('%i ms left reads %s', (ms, text) => expect(expiresIn(NOW + ms, NOW)).toBe(text))
})

describe('the shared clock', () => {
  it('ticks every minute for all listeners with one timer, and stops when nobody listens', () => {
    vi.useFakeTimers({ now: NOW - (NOW % MIN) })
    const a = vi.fn()
    const b = vi.fn()
    const offA = subscribeClock(a)
    const offB = subscribeClock(b)
    expect(vi.getTimerCount()).toBe(1)
    vi.advanceTimersByTime(59_000)
    expect(a).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1_000)
    expect([a.mock.calls.length, b.mock.calls.length]).toEqual([1, 1])
    offA()
    offB()
    expect(vi.getTimerCount()).toBe(0)
    vi.useRealTimers()
  })

  it('ticks when the minute on the clock changes, not a minute after the page asked', () => {
    vi.useFakeTimers({ now: new Date(2026, 11, 22, 14, 59, 40) })
    const tick = vi.fn()
    const off = subscribeClock(tick)
    vi.advanceTimersByTime(19_999)
    expect(tick).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1)
    expect(tick).toHaveBeenCalledTimes(1)
    vi.advanceTimersByTime(MIN)
    expect(tick).toHaveBeenCalledTimes(2)
    off()
    vi.useRealTimers()
  })
})

describe('shortDate', () => {
  const now = new Date(2026, 11, 18, 15, 30).getTime()
  it('reads the time of day for today', () => expect(shortDate(new Date(2026, 11, 18, 9, 5).getTime(), now)).toBe('09:05'))
  it('reads a short absolute date for another day this year', () => {
    expect(shortDate(new Date(2026, 11, 17, 23, 59).getTime(), now)).toBe('Dec 17')
    expect(shortDate(new Date(2026, 0, 2, 8).getTime(), now)).toBe('Jan 2')
  })
  it('adds the year for another year', () => expect(shortDate(new Date(2025, 11, 18, 8).getTime(), now)).toBe('Dec 18, 2025'))
  it('treats a clock that runs ahead as today', () => expect(shortDate(new Date(2026, 11, 18, 16, 0).getTime(), now)).toBe('16:00'))
})
