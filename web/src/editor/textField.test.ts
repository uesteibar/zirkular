import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SAVE_DELAY_MS } from './autosave'
import { TextField } from './textField'

beforeEach(() => void vi.useFakeTimers())
afterEach(() => void vi.useRealTimers())

describe('a text field', () => {
  it("does not take my text for someone else's when a write starts before a failed one has left the screen", async () => {
    const fail: ((error: Error) => void)[] = []
    const field = new TextField({
      stored: 'Old',
      write: () => new Promise<void>((_, reject) => void fail.push(reject)),
      onError: () => {},
    })
    field.focus()
    field.type('Mine', 'Mine')
    await vi.advanceTimersByTimeAsync(SAVE_DELAY_MS)
    field.moved('Mine')
    field.type('Mine too', 'Mine too')
    field.blur()
    fail[0](new Error('offline'))
    await vi.advanceTimersByTimeAsync(0)
    // The second write is on its way, and only now the screen is back to the old text.
    field.moved('Old')
    expect(fail).toHaveLength(2)
    expect(field.theirs).toBeNull()
    expect(field.shown()).toBe('Mine too')
  })
})
