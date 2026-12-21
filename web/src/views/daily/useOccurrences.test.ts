import { describe, expect, it } from 'vitest'
import type { Issue, Recurrence } from '../../replica/types'
import { occurrencesStamp, rangesToAsk } from './useOccurrences'

const rec = { id: 'rec1', updated_at: 1, paused: false } as Recurrence
const copy = { key: 'ZK-1', recurrence_id: 'rec1', status: 'todo', title: 'Report' } as Issue
const other = { key: 'ZK-2', status: 'todo', title: 'Other' } as Issue
const stampOf = (recurrences: Recurrence[], issues: Issue[]) =>
  occurrencesStamp({ recurrences: Object.fromEntries(recurrences.map((r) => [r.id, r])), issues: Object.fromEntries(issues.map((i) => [i.key, i])) })

describe('when Daily asks for upcoming periods again', () => {
  const base = stampOf([rec], [copy, other])

  it('asks again when a recurrence changes, goes or comes', () => {
    expect(stampOf([{ ...rec, updated_at: 2 }], [copy, other])).not.toBe(base)
    expect(stampOf([], [copy, other])).not.toBe(base)
  })

  it('asks again when a copy is made or closed', () => {
    expect(stampOf([rec], [copy, other, { ...copy, key: 'ZK-3' }])).not.toBe(base)
    expect(stampOf([rec], [{ ...copy, status: 'done' }, other])).not.toBe(base)
  })

  it('does not ask again for other edits', () => {
    expect(stampOf([rec], [{ ...copy, status: 'in_progress', title: 'Renamed' }, { ...other, status: 'done' }])).toBe(base)
  })
})

describe('the days Daily asks about', () => {
  it('is what the strip shows, plus the selected day’s week when the strip was paged away from it', () => {
    const week = { from: '2026-12-21', to: '2026-12-27' }
    expect(rangesToAsk(week, '2026-12-23')).toEqual([week])
    expect(rangesToAsk({ from: '2027-02-01', to: '2027-03-14' }, '2026-12-23')).toEqual([
      { from: '2027-02-01', to: '2027-03-14' },
      week,
    ])
  })
})
