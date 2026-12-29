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

describe('a space at the end, which the server does not keep', () => {
  it('stays in the field through a blur and back, so that the next word does not run into the last', async () => {
    const field = new TextField({ stored: 'Draw', write: async () => {}, onError: () => {} })
    field.focus()
    field.type('Draw the ', 'Draw the ')
    field.blur()
    await field.flush()
    field.moved('Draw the')
    expect(field.shown()).toBe('Draw the ')
    field.focus()
    expect(field.shown()).toBe('Draw the ')
  })

  it('goes once someone else writes', async () => {
    const field = new TextField({ stored: 'Draw', write: async () => {}, onError: () => {} })
    field.focus()
    field.type('Draw the ', 'Draw the ')
    field.blur()
    await field.flush()
    field.moved('Draw the')
    field.moved('Sweep')
    expect(field.shown()).toBe('Sweep')
  })
})
