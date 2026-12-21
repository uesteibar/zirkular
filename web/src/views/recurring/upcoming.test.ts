import { describe, expect, it, vi } from 'vitest'
import type { Occurrence } from '../../api'
import { loadUpcoming, upcomingOf } from './upcoming'

const occ = (recurrence_id: string, day: string, queued = false): Occurrence => ({
  recurrence_id,
  project_id: 'p1',
  at: Date.parse(`${day}T09:00:00Z`),
  day,
  title: 'Report',
  assignee_id: null,
  queued,
})

describe('the Upcoming list of a recurring issue', () => {
  it('lists every queued period first, then the next five, of that recurrence only', () => {
    const all = [
      occ('r1', '2026-12-18', true),
      occ('r1', '2026-12-19', true),
      occ('r2', '2026-12-21'),
      ...['22', '23', '24', '25', '26', '27'].map((d) => occ('r1', `2026-12-${d}`)),
    ]
    expect(upcomingOf(all, 'r1').map((o) => [o.day, o.queued])).toEqual([
      ['2026-12-18', true],
      ['2026-12-19', true],
      ['2026-12-22', false],
      ['2026-12-23', false],
      ['2026-12-24', false],
      ['2026-12-25', false],
      ['2026-12-26', false],
    ])
  })

  it('asks from the first queued day, a window at a time, until five future periods are found', async () => {
    const answers: Record<string, Occurrence[]> = {
      '2026-12-01': [occ('r1', '2026-12-01', true), occ('r1', '2027-01-01')],
      '2027-02-02': [occ('r2', '2027-02-05'), occ('r1', '2027-03-01'), occ('r1', '2027-04-01')],
      '2027-04-06': [occ('r1', '2027-05-01'), occ('r1', '2027-06-01')],
    }
    const fetch = vi.fn(async (from: string) => ({ occurrences: answers[from] ?? [] }))
    const found = await loadUpcoming({ id: 'r1', project_id: 'p1', tz: 'UTC' }, { queued: 1, next_at: Date.parse('2026-12-01T09:00:00Z') }, '2026-12-21', fetch)
    expect(fetch.mock.calls).toEqual([
      ['2026-12-01', '2027-02-01', 'p1'],
      ['2027-02-02', '2027-04-05', 'p1'],
      ['2027-04-06', '2027-06-07', 'p1'],
    ])
    expect(found.map((o) => o.day)).toEqual(['2026-12-01', '2027-01-01', '2027-03-01', '2027-04-01', '2027-05-01', '2027-06-01'])
  })

  it('starts today when nothing is queued, and stops asking after a year', async () => {
    const fetch = vi.fn(async () => ({ occurrences: [] as Occurrence[] }))
    expect(await loadUpcoming({ id: 'r1', project_id: 'p1', tz: 'UTC' }, { queued: 0, next_at: null }, '2026-12-21', fetch)).toEqual([])
    expect(fetch.mock.calls[0]).toEqual(['2026-12-21', '2027-02-21', 'p1'])
    expect(fetch).toHaveBeenCalledTimes(6)
  })
})
