import { describe, expect, it } from 'vitest'
import type { Recurrence } from '../replica/types'
import { repeatOf } from './RepeatButton'

const rec = { id: 'rec1', sentence: 'Every Friday at 16:00' } as Recurrence

describe('repeatOf', () => {
  it('offers to make an issue repeat when no recurrence made it', () => {
    expect(repeatOf({ key: 'OPS-1' }, { rec1: rec })).toEqual({ kind: 'issue', key: 'OPS-1' })
  })

  it('edits the recurrence that made a copy', () => {
    expect(repeatOf({ key: 'OPS-1', recurrence_id: 'rec1' }, { rec1: rec })).toEqual({ kind: 'recurrence', id: 'rec1', copy: 'OPS-1' })
  })

  it('offers nothing on a copy whose recurrence was deleted, since the server keeps it a copy of that one', () => {
    expect(repeatOf({ key: 'OPS-1', recurrence_id: 'rec_gone' }, { rec1: rec })).toBeNull()
  })
})
