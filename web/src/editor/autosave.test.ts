import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createAutosave, SAVE_DELAY_MS } from './autosave'

beforeEach(() => vi.useFakeTimers())
afterEach(() => vi.useRealTimers())

describe('autosave', () => {
  it('writes once, with the last value, after typing pauses', () => {
    const write = vi.fn()
    const save = createAutosave({ write, onError: vi.fn() })
    save.change('a')
    vi.advanceTimersByTime(SAVE_DELAY_MS - 1)
    save.change('ab')
    vi.advanceTimersByTime(SAVE_DELAY_MS - 1)
    expect(write).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1)
    expect(write).toHaveBeenCalledTimes(1)
    expect(write).toHaveBeenCalledWith('ab')
  })

  it('flushes at once on blur, and has nothing left to write afterwards', async () => {
    const write = vi.fn()
    const save = createAutosave({ write, onError: vi.fn() })
    save.change('a')
    await save.flush()
    expect(write).toHaveBeenCalledWith('a')
    vi.advanceTimersByTime(SAVE_DELAY_MS * 2)
    expect(write).toHaveBeenCalledTimes(1)
    await save.flush()
    expect(write).toHaveBeenCalledTimes(1)
  })

  it('writes a text typed again after it was saved: what holds it may have moved on', async () => {
    const write = vi.fn()
    const save = createAutosave({ write, onError: vi.fn() })
    save.change('a')
    await save.flush()
    save.change('a')
    await save.flush()
    expect(write).toHaveBeenCalledTimes(2)
  })

  it('has nothing left to write once the text was taken back, also after a failure that was on its way', async () => {
    const write = vi.fn().mockRejectedValue(new Error('offline'))
    const onError = vi.fn()
    const save = createAutosave({ write, onError })
    save.change('a')
    const sent = save.flush()
    save.drop()
    await sent
    await save.flush()
    expect(write).toHaveBeenCalledTimes(1)
    expect(onError).not.toHaveBeenCalled()
    expect(save.pending()).toBeUndefined()
  })

  it('reports a failed write with a way to retry, and keeps the value to retry with', async () => {
    const write = vi.fn().mockRejectedValueOnce(new Error('offline')).mockResolvedValue(undefined)
    const onError = vi.fn()
    const save = createAutosave({ write, onError })
    save.change('typed')
    await save.flush()
    expect(onError).toHaveBeenCalledTimes(1)
    const retry = onError.mock.calls[0]![1] as () => Promise<void>
    await retry()
    expect(write).toHaveBeenLastCalledWith('typed')
    expect(write).toHaveBeenCalledTimes(2)
  })

  it('writes again after a failure when the person goes on typing', async () => {
    const write = vi.fn().mockRejectedValueOnce(new Error('offline')).mockResolvedValue(undefined)
    const save = createAutosave({ write, onError: vi.fn() })
    save.change('a')
    await save.flush()
    save.change('ab')
    await save.flush()
    expect(write).toHaveBeenLastCalledWith('ab')
  })

  it('never starts a write while the one before it is still on its way, so the last text typed is the last one saved', async () => {
    const finish: (() => void)[] = []
    const write = vi.fn(() => new Promise<void>((resolve) => finish.push(resolve)))
    const save = createAutosave({ write, onError: vi.fn() })
    save.change('a')
    const first = save.flush()
    save.change('ab')
    const second = save.flush()
    await Promise.resolve()
    expect(write).toHaveBeenCalledTimes(1)
    finish[0]!()
    await first
    await Promise.resolve()
    expect(write).toHaveBeenCalledTimes(2)
    expect(write).toHaveBeenLastCalledWith('ab')
    finish[1]!()
    await second
  })
})
