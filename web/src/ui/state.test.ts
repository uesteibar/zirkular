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

describe('the sidebar width and rail', () => {
  beforeEach(() => memory.clear())

  it('start at the default width, open', async () => {
    const ui = (await reload()).getState()
    expect(ui.sideWidth).toBe(244)
    expect(ui.sideRail).toBe(false)
  })

  it('survive a reload', async () => {
    const first = await reload()
    first.getState().setSide({ rail: false, width: 312 })
    first.getState().toggleSideRail()
    const second = (await reload()).getState()
    expect(second.sideWidth).toBe(312)
    expect(second.sideRail).toBe(true)
  })

  it('keep the open width while the rail is on, so the button opens it back', async () => {
    const ui = await reload()
    ui.getState().setSide({ rail: false, width: 280 })
    ui.getState().toggleSideRail()
    ui.getState().toggleSideRail()
    expect(ui.getState()).toMatchObject({ sideRail: false, sideWidth: 280 })
  })

  it('go back to the default on a reset, and open the rail', async () => {
    const ui = await reload()
    ui.getState().setSide({ rail: true, width: 330 })
    ui.getState().resetSide()
    expect(ui.getState()).toMatchObject({ sideRail: false, sideWidth: 244 })
  })

  it('are not stored while a drag is still going', async () => {
    const ui = await reload()
    ui.getState().setSide({ rail: false, width: 333 }, false)
    expect((await reload()).getState().sideWidth).toBe(244)
  })
})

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
