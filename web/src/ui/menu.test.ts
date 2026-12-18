import { afterEach, describe, expect, it } from 'vitest'
import { closeMenu, openMenu, useMenu, type MenuConfig } from './menu'

const anchor = { getBoundingClientRect: () => ({}) as DOMRect } as Element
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
