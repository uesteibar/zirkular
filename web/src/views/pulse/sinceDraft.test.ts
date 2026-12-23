import { beforeEach, describe, expect, it } from 'vitest'
import { dropSince, endSince, openSince, sinceDayPicked, sinceTimePicked, useSinceDraft } from './sinceDraft'

const wall = (text: string) => new Date(text).getTime()
const now = wall('2026-12-23T10:12')
const at = () => useSinceDraft.getState().at

describe('the moment being picked', () => {
  beforeEach(dropSince)

  it('counts as a change when its row opens it', () => {
    openSince(wall('2026-12-22T10:12'), now, true)
    expect(endSince()).toBe(wall('2026-12-22T10:00'))
    expect(at()).toBeNull()
  })

  it('gives nothing when the menu showed the picked one and nothing moved', () => {
    openSince(wall('2026-12-09T07:15'), now, false)
    expect(endSince()).toBeNull()
  })

  it('keeps the time on another day and stops today at now', () => {
    openSince(wall('2026-12-22T18:30'), now, false)
    sinceDayPicked(wall('2026-12-19T00:00'), now)
    expect(at()).toBe(wall('2026-12-19T18:30'))
    sinceDayPicked(wall('2026-12-23T00:00'), now)
    expect(endSince()).toBe(wall('2026-12-23T10:00'))
  })

  it('takes the ruler’s time on its day, and not after now', () => {
    openSince(wall('2026-12-23T07:15'), now, false)
    sinceTimePicked('09:30', now)
    expect(at()).toBe(wall('2026-12-23T09:30'))
    sinceTimePicked('23:45', now)
    expect(endSince()).toBe(wall('2026-12-23T10:00'))
  })

  it('is forgotten when dropped', () => {
    openSince(now, now, true)
    dropSince()
    expect(endSince()).toBeNull()
  })
})
