import { isoDay, pad } from './dueDate'

/** A time of day is `HH:MM`, 24 hours. The ruler has one step for each quarter of an hour, counted from midnight. */
const HOUR_MIN = 60
const DAY_MIN = 24 * HOUR_MIN
export const STEP_MIN = 15
export const STEPS_PER_HOUR = HOUR_MIN / STEP_MIN
export const STEPS = DAY_MIN / STEP_MIN
/** 23:45: the last step a due time can take. */
export const LAST_STEP = STEPS - 1

/** 23:59: the last minute someone can type. */
export const LAST_MINUTE = DAY_MIN - 1

export const minutesOf = (time: string) => Number(time.slice(0, 2)) * HOUR_MIN + Number(time.slice(3))
const timeOf = (minutes: number) => `${pad(Math.floor(minutes / HOUR_MIN))}:${pad(minutes % HOUR_MIN)}`
const clamp = (n: number, min: number, max: number) => Math.min(max, Math.max(min, n))

const NAMED: Record<string, string> = { noon: '12:00', midnight: '00:00' }
const TYPED = /^(\d{1,2})(?:[:.h]?(\d{2}))?\s*(am|pm|a|p)?$/

/** What someone types for a time: `15`, `1530`, `15:30`, `3pm`, `3:30 pm`, `noon`. Null when it is no time of day. */
export function parseTime(text: string): string | null {
  const typed = text.trim().toLowerCase()
  if (NAMED[typed]) return NAMED[typed]
  const m = TYPED.exec(typed)
  if (!m) return null
  let hour = Number(m[1])
  const minute = Number(m[2] ?? 0)
  const half = m[3]?.[0]
  if (half) {
    if (hour < 1 || hour > 12) return null
    hour = (hour % 12) + (half === 'p' ? 12 : 0)
  }
  return hour < 24 && minute < HOUR_MIN ? timeOf(hour * HOUR_MIN + minute) : null
}

const MORNING = '09:00'
const LAST_HOUR = 23

/** The time `Add time` starts from: the next full hour today, the morning on any other day. */
export const startTime = (day: string, now = new Date()): string =>
  day === isoDay(now) ? `${pad(Math.min(now.getHours() + 1, LAST_HOUR))}:00` : MORNING

/** A key press on the time: a quarter goes to the next one on the clock, an hour keeps the minutes. It stays inside the day. */
export function laterBy(time: string, by: number): string {
  const at = minutesOf(time)
  const whole = by > 0 ? Math.floor : Math.ceil
  const to = (Math.abs(by) === STEP_MIN ? whole(at / STEP_MIN) * STEP_MIN : at) + by
  return timeOf(clamp(to, 0, Math.max(at, LAST_STEP * STEP_MIN)))
}

/** What the up and down keys add to the time, in the field and on the ruler alike. */
export const KEY_MIN: Record<string, number> = { ArrowUp: STEP_MIN, ArrowDown: -STEP_MIN, PageUp: HOUR_MIN, PageDown: -HOUR_MIN }

/** The place of a time on the ruler, in steps: a minute between two steps has a place between them. */
export const stepOf = (time: string) => minutesOf(time) / STEP_MIN
/** The time a place on the ruler reads as. */
export const stepAt = (place: number) => timeOf(clamp(Math.round(place), 0, LAST_STEP) * STEP_MIN)

/** The fastest a ruler is thrown, in steps per ms. */
export const FULL_SPEED = 0.15
/** How long a throw takes to lose its speed (the time constant, ms), and the quick way of a ruler sent to a place. */
const COAST_MS = 230
const GLIDE_MS = 70
/** Closer than this to its place, in steps, the ruler is there. */
const RESTING = 0.02

/** Where a ruler is, some ms after it left. A function of the time, so the frame rate of the screen changes nothing. */
export type Motion = (ms: number) => { place: number; resting: boolean }

/** A ruler sent from one place to another: quick at first, and it slows into it. */
export function glide(from: number, to: number, slowing = GLIDE_MS): Motion {
  return (ms) => {
    const left = (to - from) * Math.exp(-ms / slowing)
    return Math.abs(left) < RESTING ? { place: to, resting: true } : { place: to - left, resting: false }
  }
}

/** A ruler let go at `from` with a speed. The step it rests on is chosen at once, so it slows into it and never turns back. */
export function fling(from: number, speed: number, last = LAST_STEP): Motion {
  const thrown = clamp(speed, -FULL_SPEED, FULL_SPEED)
  const rest = clamp(Math.round(from + thrown * COAST_MS), 0, last)
  // The first instant keeps the speed of the hand.
  return glide(from, rest, thrown ? clamp((rest - from) / thrown, GLIDE_MS, COAST_MS) : GLIDE_MS)
}
