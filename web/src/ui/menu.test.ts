import { afterEach, beforeAll, describe, expect, it } from 'vitest'
import { closeMenu, filterItems, openMenu, useMenu, type MenuConfig } from './menu'

/** These tests run in node: a stand-in Element so `instanceof Element` tells a real control from a virtual anchor. */
class TestElement {
  private attrs = new Set<string>()
  getBoundingClientRect = () => ({}) as DOMRect
  setAttribute(name: string) {
    this.attrs.add(name)
  }
  removeAttribute(name: string) {
    this.attrs.delete(name)
  }
  hasAttribute(name: string) {
    return this.attrs.has(name)
  }
}

beforeAll(() => {
  if (typeof globalThis.Element === 'undefined') Object.defineProperty(globalThis, 'Element', { value: TestElement })
})

/** The control a menu opens from: only what the menu touches, since these tests have no DOM. */
function control() {
  const el = new TestElement() as unknown as Element
  return { el, pressed: () => (el as unknown as TestElement).hasAttribute('data-menu-open') }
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

describe('a virtual anchor', () => {
  afterEach(() => {
    closeMenu()
    useMenu.setState({ lastClosed: null })
  })

  it('stores the menu without throwing and clears the previous opener', () => {
    const chip = control()
    openMenu(chip.el, config({ sig: 'first' }))
    expect(chip.pressed()).toBe(true)
    const virtual = { getBoundingClientRect: () => ({}) as DOMRect } as Element
    expect(() => openMenu(virtual, config({ sig: 'mention' }))).not.toThrow()
    expect(useMenu.getState().menu?.sig).toBe('mention')
    expect(chip.pressed()).toBe(false)
  })
})

describe('filterItems', () => {
  it('matches the extra search text besides the label, never the hint', () => {
    const cfg = config({
      items: [
        { id: 'p_1', label: 'Tracker', hint: 'ZIR', search: 'ZIR' },
        { id: 'x', label: 'Other', hint: 'ZIR' },
      ],
    })
    expect(filterItems(cfg, 'zir').map((x) => x.id)).toEqual(['p_1'])
    expect(filterItems(cfg, 'other').map((x) => x.id)).toEqual(['x'])
  })
})
