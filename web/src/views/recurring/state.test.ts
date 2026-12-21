import { describe, expect, it } from 'vitest'
import { recurringState } from './state'

const TODAY = '2026-12-21'
const TUE_9_MADRID = Date.UTC(2026, 11, 22, 8)
const read = { next_at: TUE_9_MADRID, queued: 0, ended: false }

describe('the state a recurring row shows', () => {
  it('says when the next copy comes, on its day in the rule’s zone', () => {
    expect(recurringState({ paused: false, tz: 'Europe/Madrid' }, read, TODAY)).toEqual({ kind: 'next', text: 'Next Tue 22 Dec' })
    expect(recurringState({ paused: false, tz: 'Pacific/Kiritimati' }, { ...read, next_at: Date.UTC(2026, 11, 22, 11) }, TODAY)).toEqual({ kind: 'next', text: 'Next Wed 23 Dec' })
  })

  it('counts the periods waiting for the open copy to close', () => {
    expect(recurringState({ paused: false, tz: 'Europe/Madrid' }, { ...read, queued: 2 }, TODAY)).toEqual({ kind: 'queued', text: '2 queued' })
  })

  it('says Paused over anything else, and Ended once no period is left', () => {
    expect(recurringState({ paused: true, tz: 'Europe/Madrid' }, { ...read, queued: 2 }, TODAY)).toEqual({ kind: 'paused', text: 'Paused' })
    expect(recurringState({ paused: false, tz: 'Europe/Madrid' }, { next_at: null, queued: 0, ended: true }, TODAY)).toEqual({ kind: 'ended', text: 'Ended' })
  })

  it('shows Paused without the server, and nothing else until the server has answered', () => {
    expect(recurringState({ paused: true, tz: 'Europe/Madrid' }, undefined, TODAY)).toEqual({ kind: 'paused', text: 'Paused' })
    expect(recurringState({ paused: false, tz: 'Europe/Madrid' }, undefined, TODAY)).toBeNull()
  })
})
