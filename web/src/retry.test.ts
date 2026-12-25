import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { RETRY_MIN_MS, whenReached } from './retry'

describe('code that is fetched when it is first needed', () => {
  beforeEach(() => vi.useFakeTimers())
  afterEach(() => vi.useRealTimers())

  it('does not fail when it is out of reach: it arrives once the server is back', async () => {
    const chunk = { default: 'editor' }
    const load = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('Failed to fetch dynamically imported module'))
      .mockRejectedValueOnce(new TypeError('Failed to fetch dynamically imported module'))
      .mockResolvedValue(chunk)
    const arrived = vi.fn()
    void whenReached(load).then(arrived)
    await vi.advanceTimersByTimeAsync(RETRY_MIN_MS)
    expect(arrived).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(2 * RETRY_MIN_MS)
    expect(arrived).toHaveBeenCalledWith(chunk)
  })
})
