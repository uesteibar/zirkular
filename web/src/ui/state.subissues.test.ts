import { beforeEach, describe, expect, it, vi } from 'vitest'

const memory = new Map<string, string>()
vi.stubGlobal('localStorage', {
  getItem: (k: string) => memory.get(k) ?? null,
  setItem: (k: string, v: string) => void memory.set(k, v),
})

/** A fresh store, as after a page reload. */
const reload = async () => {
  vi.resetModules()
  return (await import('./state')).useUi
}

describe('the show sub-issues setting', () => {
  beforeEach(() => memory.clear())

  it('is on by default', async () => {
    expect((await reload()).getState().showSubIssues).toBe(true)
  })

  it('is stored under zk-subs and survives a reload', async () => {
    const first = await reload()
    first.getState().toggleSubIssues()
    expect(first.getState().showSubIssues).toBe(false)
    expect(memory.get('zk-subs')).toBe('0')
    expect((await reload()).getState().showSubIssues).toBe(false)
    const again = await reload()
    again.getState().toggleSubIssues()
    expect((await reload()).getState().showSubIssues).toBe(true)
  })
})
