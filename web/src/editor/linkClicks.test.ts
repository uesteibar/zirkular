import { describe, expect, it, vi } from 'vitest'
import { linkClicks } from './linkClicks'

type Anchor = { href: string; closest: (selector: string) => object | null }

const textLink: Anchor = { href: 'https://example.com/', closest: () => null }
/** The anchor of an issue or file chip: it sits inside a part of the editor that is not editable. */
const chipLink: Anchor = { href: 'https://example.com/issue', closest: () => ({}) }

const press = (a: Anchor | null, keys: Partial<MouseEvent> = {}) => ({
  button: 0,
  shiftKey: false,
  altKey: false,
  clientX: 10,
  clientY: 10,
  metaKey: false,
  ctrlKey: false,
  target: { closest: (selector: string) => (selector === 'a' ? a : null) },
  preventDefault: vi.fn(),
  ...keys,
})

const setup = () => {
  const open = vi.fn()
  const handlers = linkClicks(open)
  const run = (type: 'mousedown' | 'click', event: ReturnType<typeof press>) => handlers[type](null, event as unknown as MouseEvent)
  return { open, run }
}

describe('a click on a link in the description', () => {
  it.each([
    ['a plain click', {}],
    ['⌘+click', { metaKey: true }],
    ['Ctrl+click', { ctrlKey: true }],
  ])('opens it once on %s, and the editor gets no focus or caret', (_, keys) => {
    const { open, run } = setup()
    const down = press(textLink, keys)
    const click = press(textLink, keys)

    expect(run('mousedown', down)).toBe(true)
    expect(run('click', click)).toBe(true)

    expect(down.preventDefault).toHaveBeenCalled()
    expect(click.preventDefault).toHaveBeenCalled()
    expect(open.mock.calls).toEqual([['https://example.com/']])
  })

  it('does not open after a drag that starts and ends on it', () => {
    const { open, run } = setup()
    run('mousedown', press(textLink))
    run('click', press(textLink, { clientX: 50 }))
    expect(open).not.toHaveBeenCalled()
  })

  it.each([
    ['Shift+click', textLink, { shiftKey: true }],
    ['Alt+click', textLink, { altKey: true }],
    ['the middle button', textLink, { button: 1 }],
    ['a click beside a link', null, {}],
    ['a click on a chip', chipLink, {}],
  ])('leaves %s to the editor and the browser', (_, a, keys) => {
    const { open, run } = setup()
    const down = press(a, keys)
    const click = press(a, keys)

    expect(run('mousedown', down)).toBe(false)
    expect(run('click', click)).toBe(false)

    expect(down.preventDefault).not.toHaveBeenCalled()
    expect(click.preventDefault).not.toHaveBeenCalled()
    expect(open).not.toHaveBeenCalled()
  })
})
