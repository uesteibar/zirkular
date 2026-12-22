import { useSyncExternalStore } from 'react'

const MINUTE = 60_000
const HOUR = 60 * MINUTE
const DAY = 24 * HOUR
const WEEK = 7 * DAY
const TICK_MS = MINUTE

/** Compact age: now, 5m, 3h, 2d, 1w. */
export function rel(at: number, now = Date.now()): string {
  const ms = Math.max(0, now - at)
  if (ms < MINUTE) return 'now'
  if (ms < HOUR) return Math.round(ms / MINUTE) + 'm'
  if (ms < DAY) return Math.floor(ms / HOUR) + 'h'
  if (ms < WEEK) return Math.floor(ms / DAY) + 'd'
  return Math.floor(ms / WEEK) + 'w'
}

export function relLong(at: number, now = Date.now()): string {
  return rel(at, now) === 'now' ? 'just now' : rel(at, now) + ' ago'
}

const plural = (n: number, unit: string) => `${n} ${unit}${n === 1 ? '' : 's'}`

/** How long until something lapses: in 7 days, in 3 hours, in 10 minutes. */
export function expiresIn(at: number, now = Date.now()): string {
  const ms = at - now
  if (ms <= 0) return 'now'
  if (ms < MINUTE) return 'in under a minute'
  if (ms < HOUR) return 'in ' + plural(Math.floor(ms / MINUTE), 'minute')
  if (ms < DAY) return 'in ' + plural(Math.floor(ms / HOUR), 'hour')
  return 'in ' + plural(Math.round(ms / DAY), 'day')
}

const SHORT_DATE_LOCALE = 'en-US'
const TIME_OF_DAY_LOCALE = 'en-GB'

/** What a list shows for "when": the time for today, else "Dec 18", with the year for another year. */
export function shortDate(at: number, now = Date.now()): string {
  const d = new Date(at)
  const today = new Date(now)
  if (d.toDateString() === today.toDateString()) {
    return d.toLocaleTimeString(TIME_OF_DAY_LOCALE, { hour: '2-digit', minute: '2-digit' })
  }
  const date = d.toLocaleDateString(SHORT_DATE_LOCALE, { month: 'short', day: 'numeric' })
  return d.getFullYear() === today.getFullYear() ? date : `${date}, ${d.getFullYear()}`
}

/** The full timestamp for a tooltip: Mon, 5 Jan 2026, 14:03. */
export function abs(at: number): string {
  const d = new Date(at)
  const day = d.toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' })
  return day + ', ' + d.toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' })
}

let clock = Date.now()
const listeners = new Set<() => void>()
let timer: ReturnType<typeof setTimeout> | undefined

/** The next tick falls when the minute on the clock changes: a due time is late from then on, not up to a minute after. */
function tickNextMinute() {
  timer = setTimeout(() => {
    clock = Date.now()
    tickNextMinute()
    listeners.forEach((l) => l())
  }, TICK_MS - (Date.now() % TICK_MS))
}

/** One shared timer for every age label on the page: it runs while something listens. */
export function subscribeClock(listener: () => void): () => void {
  listeners.add(listener)
  if (listeners.size === 1) {
    clock = Date.now()
    tickNextMinute()
  }
  return () => {
    listeners.delete(listener)
    if (listeners.size === 0) clearTimeout(timer)
  }
}

/** Re-renders the caller once a minute so ages stay true. */
export function useNow(): number {
  return useSyncExternalStore(subscribeClock, () => clock)
}
