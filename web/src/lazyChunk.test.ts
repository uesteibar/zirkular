import { describe, expect, it, vi } from 'vitest'
import { staysWaiting } from './lazyChunk'

describe('code that is fetched when it is first needed', () => {
  it('arrives when it can be fetched', async () => {
    const chunk = { default: 'editor' }
    await expect(staysWaiting(async () => chunk)).resolves.toBe(chunk)
  })

  it('does not fail when it is out of reach, so what stands in for it stays', async () => {
    const settled = vi.fn()
    void staysWaiting(() => Promise.reject(new TypeError('Failed to fetch dynamically imported module'))).then(settled, settled)
    await new Promise((done) => setTimeout(done))
    expect(settled).not.toHaveBeenCalled()
  })
})
