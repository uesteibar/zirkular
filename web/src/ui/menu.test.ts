import { afterEach, describe, expect, it } from 'vitest'
import { closeMenu, openMenu, useMenu, type MenuConfig } from './menu'

/** The control a menu opens from: only what the menu touches, since these tests have no DOM. */
function control() {
  const attrs = new Set<string>()
  const el = {
    getBoundingClientRect: () => ({}) as DOMRect,
    setAttribute: (name: string) => attrs.add(name),
    removeAttribute: (name: string) => attrs.delete(name),
  } as unknown as Element
  return { el, pressed: () => attrs.has('data-menu-open') }
}

const anchor = control().el
const items = [
  { id: '', label: 'No epic' },
  { id: 'a', label: 'Onboarding' },
  { id: 'b', label: 'Billing' },
]
const config = (over: Partial<MenuConfig>): MenuConfig => ({ sig: 't', kind: 'pick', title: 'Epic', items, selected: () => [], onPick: () => {}, ...over })

describe('where a menu starts highlighted', () => {
  afterEach(() => {
    closeMenu()
    useMenu.setState({ lastClosed: null })
  })

  it('on the current value when the menu asks for it', () => {
    openMenu(anchor, config({ selected: () => ['b'], startOnSelected: true }))
    expect(useMenu.getState().menu?.active).toBe(2)
  })

  it('on the first row otherwise', () => {
    openMenu(anchor, config({ selected: () => ['b'] }))
    expect(useMenu.getState().menu?.active).toBe(0)
  })

  it('on the first row when the current value is not listed', () => {
    openMenu(anchor, config({ selected: () => ['gone'], startOnSelected: true }))
    expect(useMenu.getState().menu?.active).toBe(0)
  })
})

describe('the control a menu opens from', () => {
  afterEach(() => {
    closeMenu()
    useMenu.setState({ lastClosed: null })
  })

  it('reads as pressed while its menu is open', () => {
    const chip = control()
    openMenu(chip.el, config({}))
    expect(chip.pressed()).toBe(true)
    closeMenu()
    expect(chip.pressed()).toBe(false)
  })

  it('lets go when another control opens a menu', () => {
    const status = control()
    const labels = control()
    openMenu(status.el, config({ sig: 'status' }))
    openMenu(labels.el, config({ sig: 'labels' }))
    expect([status.pressed(), labels.pressed()]).toEqual([false, true])
  })
})
