import { describe, expect, it } from 'vitest'
import { clearEdge } from './toast-lift'

// The stack would end at 770 and is 40 high; y grows downwards, as on screen.
describe('where the stack ends', () => {
  it('stays at its foot when nothing is there', () => {
    expect(clearEdge(770, 40, [])).toBe(770)
    expect(clearEdge(770, 40, [{ top: 400, bottom: 450 }])).toBe(770)
  })

  it('goes above a comment box docked at the bottom', () => {
    expect(clearEdge(770, 40, [{ top: 728, bottom: 774 }])).toBe(720)
  })

  it('goes on up until the whole stack is clear', () => {
    expect(clearEdge(770, 134, [{ top: 728, bottom: 774 }, { top: 640, bottom: 690 }])).toBe(632)
  })

  it('stays at its foot when there is no room above', () => {
    expect(clearEdge(770, 134, [{ top: 100, bottom: 774 }])).toBe(770)
  })
})
