import { afterEach, describe, expect, it } from 'vitest'
import type { Status } from '../replica/types'
import { dueLabel, dueLong, dueOf, dueWrite, isOverdue, localMoment, monthGrid, openOn, sameDue } from './dueDate'

const NOW = new Date(2026, 11, 18, 15, 30) // Dec 18, 2026, local
const MADRID = 'Europe/Madrid'
const NEW_YORK = 'America/New_York'

const home = process.env.TZ
/** Node reads `TZ` again on every change, so a test can be a reader in another place. */
const readIn = (zone: string) => {
  process.env.TZ = zone
}
afterEach(() => {
  if (home === undefined) delete process.env.TZ
  else process.env.TZ = home
})

const onDay = (due_date: string | null, status: Status = 'todo') => ({ due_date, due_at: null, status })
/** Set in Madrid for Dec 24 at 15:00, and for Dec 24 at 02:30: still Dec 23 in New York. */
const AFTERNOON = { due_date: '2026-12-24', due_at: Date.parse('2026-12-24T14:00:00Z'), status: 'todo' as Status }
const LATE_NIGHT = { due_date: '2026-12-24', due_at: Date.parse('2026-12-24T01:30:00Z'), status: 'todo' as Status }

describe('dueOf', () => {
  it.each([
    [MADRID, { day: '2026-12-24', time: '15:00' }, { day: '2026-12-24', time: '02:30' }],
    [NEW_YORK, { day: '2026-12-24', time: '09:00' }, { day: '2026-12-23', time: '20:30' }],
  ])('reads a time as the local day and clock in %s', (zone, afternoon, lateNight) => {
    readIn(zone)
    expect(dueOf(AFTERNOON)).toEqual(afternoon)
    expect(dueOf(LATE_NIGHT)).toEqual(lateNight)
  })

  it.each([MADRID, NEW_YORK])('keeps a day with no time the same day in %s', (zone) => {
    readIn(zone)
    expect(dueOf(onDay('2026-12-24'))).toEqual({ day: '2026-12-24', time: null })
    expect(dueOf(onDay(null))).toBeNull()
  })
})

describe('dueLabel', () => {
  it('is the short date, with the year only when it is not the current one', () => {
    expect(dueLabel('2026-12-20', NOW)).toBe('Dec 20')
    expect(dueLabel('2027-01-05', NOW)).toBe('Jan 5, 2027')
    expect(dueLabel('2025-12-31', NOW)).toBe('Dec 31, 2025')
  })

  it('ends with the time when there is one', () => {
    expect(dueLabel({ day: '2026-12-24', time: '15:00' }, NOW)).toBe('Dec 24, 15:00')
    expect(dueLabel({ day: '2027-01-05', time: '15:00' }, NOW)).toBe('Jan 5, 2027, 15:00')
    expect(dueLabel({ day: '2026-12-24', time: null }, NOW)).toBe('Dec 24')
    expect(dueLong({ day: '2026-12-24', time: '15:00' })).toBe('Thursday, December 24, 2026, 15:00')
  })
})

describe('isOverdue', () => {
  it('is a day before today on an open issue', () => {
    expect(isOverdue(onDay('2026-12-17'), NOW)).toBe(true)
    expect(isOverdue(onDay('2026-12-17', 'in_progress'), NOW)).toBe(true)
  })

  it('is not late on the day itself, or before it', () => {
    expect(isOverdue(onDay('2026-12-18'), NOW)).toBe(false)
    expect(isOverdue(onDay('2026-12-19'), NOW)).toBe(false)
  })

  it.each([MADRID, NEW_YORK])('with a time, is late from that moment on, also in %s', (zone) => {
    readIn(zone)
    expect(isOverdue(AFTERNOON, new Date(AFTERNOON.due_at - 1))).toBe(false)
    expect(isOverdue(AFTERNOON, new Date(AFTERNOON.due_at))).toBe(true)
  })

  it('never applies to a Done or Canceled issue, or to no date', () => {
    expect(isOverdue(onDay('2020-01-01', 'done'), NOW)).toBe(false)
    expect(isOverdue(onDay('2020-01-01', 'canceled'), NOW)).toBe(false)
    expect(isOverdue({ ...AFTERNOON, status: 'done' }, new Date(AFTERNOON.due_at + 1))).toBe(false)
    expect(isOverdue(onDay(null), NOW)).toBe(false)
  })
})

describe('dueWrite', () => {
  it.each([MADRID, NEW_YORK])('sends day, time and zone together, in the zone of the device in %s', (zone) => {
    readIn(zone)
    const day = { due_date: '2026-12-24', due_time: '15:00', due_tz: zone }
    expect(dueWrite({ day: '2026-12-24', time: '15:00' }, false)).toEqual(day)
    expect(dueWrite({ day: '2026-12-24', time: '15:00' }, true)).toEqual(day)
  })

  it('takes the time off only an issue that has one, and clears everything with the day', () => {
    expect(dueWrite({ day: '2026-12-24', time: null }, true)).toEqual({ due_date: '2026-12-24', due_time: null })
    expect(dueWrite({ day: '2026-12-24', time: null }, false)).toEqual({ due_date: '2026-12-24' })
    expect(dueWrite(null, true)).toEqual({ due_date: null })
  })
})

describe('localMoment', () => {
  it.each([
    [MADRID, '2026-12-24T14:00:00Z'],
    [NEW_YORK, '2026-12-24T20:00:00Z'],
  ])('is the moment of a day and time in %s', (zone, iso) => {
    readIn(zone)
    expect(localMoment('2026-12-24', '15:00')).toBe(Date.parse(iso))
  })

  it('moves a skipped time forward and takes a repeated one the first time, as the server does', () => {
    readIn(MADRID)
    expect(localMoment('2027-03-28', '02:30')).toBe(Date.parse('2027-03-28T01:30:00Z'))
    expect(localMoment('2026-10-25', '02:30')).toBe(Date.parse('2026-10-25T00:30:00Z'))
  })
})

describe('sameDue', () => {
  it('tells a change of only the time from no change', () => {
    const at = { day: '2026-12-24', time: '15:00' }
    expect(sameDue(at, { ...at })).toBe(true)
    expect(sameDue(at, { ...at, time: '15:15' })).toBe(false)
    expect(sameDue(at, { ...at, time: null })).toBe(false)
    expect(sameDue(null, null)).toBe(true)
    expect(sameDue(at, null)).toBe(false)
  })
})

describe('monthGrid', () => {
  it('lays a month out in Monday-first weeks, padded with nulls', () => {
    const weeks = monthGrid(2026, 11) // Dec 2026 starts on a Tuesday
    expect(weeks[0]).toEqual([null, '2026-12-01', '2026-12-02', '2026-12-03', '2026-12-04', '2026-12-05', '2026-12-06'])
    expect(weeks.every((w) => w.length === 7)).toBe(true)
    expect(weeks.flat().filter(Boolean)).toHaveLength(31)
  })

  it('knows a leap February', () => {
    expect(monthGrid(2028, 1).flat().filter(Boolean)).toHaveLength(29)
    expect(monthGrid(2027, 1).flat().filter(Boolean)).toHaveLength(28)
  })
})

describe('openOn', () => {
  it('opens on the due date, else on today', () => {
    expect(openOn('2027-03-09', NOW)).toEqual({ year: 2027, month: 2 })
    expect(openOn(null, NOW)).toEqual({ year: 2026, month: 11 })
  })
})
