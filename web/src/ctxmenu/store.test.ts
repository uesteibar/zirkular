import { afterEach, describe, expect, it } from 'vitest'
import { closeCtx, openCtx } from './store'

/** A row or card: only what the menu touches, since these tests have no DOM. */
function row() {
  const attrs = new Set<string>()
  const el = { setAttribute: (name: string) => attrs.add(name), removeAttribute: (name: string) => attrs.delete(name) } as unknown as Element
  return { el, held: () => attrs.has('data-menu-open') }
}

const at = (target: Element) => ({ key: 'ZIR-1', x: 10, y: 10, origin: 'mouse' as const, sheet: false, row: target })

describe('the row a context menu was opened on', () => {
  afterEach(() => closeCtx())

  it('stays highlighted until the menu closes', () => {
    const r = row()
    openCtx(at(r.el))
    expect(r.held()).toBe(true)
    closeCtx()
    expect(r.held()).toBe(false)
  })

  it('lets go when the menu opens on another row', () => {
    const first = row()
    const second = row()
    openCtx(at(first.el))
    openCtx(at(second.el))
    expect([first.held(), second.held()]).toEqual([false, true])
  })
})
