import { describe, expect, it } from 'vitest'
import { dueLabel, isOverdue, monthGrid, openOn } from './dueDate'

const NOW = new Date(2026, 11, 18, 15, 30) // Dec 18, 2026, local

describe('dueLabel', () => {
  it('is the short date, with the year only when it is not the current one', () => {
    expect(dueLabel('2026-12-20', NOW)).toBe('Dec 20')
    expect(dueLabel('2027-01-05', NOW)).toBe('Jan 5, 2027')
    expect(dueLabel('2025-12-31', NOW)).toBe('Dec 31, 2025')
  })
})

describe('isOverdue', () => {
  it('is a day before today on an open issue', () => {
    expect(isOverdue('2026-12-17', 'todo', NOW)).toBe(true)
    expect(isOverdue('2026-12-17', 'in_progress', NOW)).toBe(true)
  })

  it('is not late on the day itself, or before it', () => {
    expect(isOverdue('2026-12-18', 'todo', NOW)).toBe(false)
    expect(isOverdue('2026-12-19', 'todo', NOW)).toBe(false)
  })

  it('never applies to a Done or Canceled issue, or to no date', () => {
    expect(isOverdue('2020-01-01', 'done', NOW)).toBe(false)
    expect(isOverdue('2020-01-01', 'canceled', NOW)).toBe(false)
    expect(isOverdue(null, 'todo', NOW)).toBe(false)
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
