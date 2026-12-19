import { describe, expect, it, vi } from 'vitest'
import { UNDO_WINDOW_MS } from '../replica/actions'
import { nextEntryId, takeBack } from './inboxReceipt'
import type { InboxEntry } from './requestGroups'

const entry = (id: string): InboxEntry => ({ kind: 'one', id, request: { id } as never })

describe('nextEntryId', () => {
  const list = [entry('a'), entry('b'), entry('c')]

  it('opens the entry that took the closed one’s place', () => {
    expect(nextEntryId(list, 'a')).toBe('b')
    expect(nextEntryId(list, 'b')).toBe('c')
  })

  it('opens the one before when the closed entry was last', () => {
    expect(nextEntryId(list, 'c')).toBe('b')
  })

  it('opens nothing when it was the only one', () => {
    expect(nextEntryId([entry('a')], 'a')).toBeNull()
  })

  it('opens the first when the closed entry was not in the list', () => {
    expect(nextEntryId(list, 'x')).toBe('a')
  })
})

describe('takeBack', () => {
  const answer = (id: string, at: number) => ({ id, at, handle: { undo: vi.fn().mockResolvedValue(true) } })

  it('undoes with the handle inside the window', async () => {
    const a = answer('r1', 1000)
    const reopen = vi.fn()
    await takeBack([a], 1000 + UNDO_WINDOW_MS - 1, reopen)
    expect(a.handle.undo).toHaveBeenCalledOnce()
    expect(reopen).not.toHaveBeenCalled()
  })

  it('reopens the request once the window has passed', async () => {
    const a = answer('r1', 1000)
    const reopen = vi.fn().mockResolvedValue(true)
    await takeBack([a], 1000 + UNDO_WINDOW_MS, reopen)
    expect(reopen).toHaveBeenCalledWith('r1')
    expect(a.handle.undo).not.toHaveBeenCalled()
  })

  it('takes back every answer that closed a bundle', async () => {
    const [a, b] = [answer('r1', 1000), answer('r2', 1000)]
    const reopen = vi.fn()
    await takeBack([a, b], 2000, reopen)
    expect(a.handle.undo).toHaveBeenCalledOnce()
    expect(b.handle.undo).toHaveBeenCalledOnce()
  })
})
