// @vitest-environment jsdom
import { act, type ReactElement } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { onEscapeWhenTop, useEscape, whenTopLayer } from './useEscape'

/** A dialog that closes on Escape, mounted into its own root so that the order of mounting is the test's. */
function Layer({ name, onClose }: { name: string; onClose: (name: string) => void }) {
  useEscape(() => onClose(name))
  return null
}

const escape = () => act(() => void document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })))

let host: HTMLElement
let roots: Root[]

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  host = document.body.appendChild(document.createElement('div'))
  roots = []
})
afterEach(() => {
  roots.forEach((r) => act(() => r.unmount()))
  host.remove()
})

const mount = (el: ReactElement) => {
  const root = createRoot(host.appendChild(document.createElement('div')))
  roots.push(root)
  act(() => root.render(el))
  return root
}

describe('useEscape', () => {
  it('closes only the newest open layer, and the next Escape the one under it', () => {
    const closed: string[] = []
    const onClose = (name: string) => closed.push(name)
    mount(<Layer name="under" onClose={onClose} />)
    const over = mount(<Layer name="over" onClose={onClose} />)

    escape()
    expect(closed).toEqual(['over'])

    act(() => over.unmount())
    escape()
    expect(closed).toEqual(['over', 'under'])
  })

  // The description editor prevents Escape (it selects the block): the dialog around it still closes.
  it('closes on a key that a field inside the dialog prevented', () => {
    const closed = vi.fn()
    mount(<Layer name="dialog" onClose={closed} />)
    const field = host.appendChild(document.createElement('textarea'))
    field.addEventListener('keydown', (e) => e.preventDefault())

    act(() => void field.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })))
    expect(closed).toHaveBeenCalledWith('dialog')
  })
})

describe('key listeners of a layer', () => {
  const press = (key: string) => new KeyboardEvent('keydown', { key })
  const keysHandled = (handle: ReturnType<typeof vi.fn>) => handle.mock.calls.map(([e]) => (e as KeyboardEvent).key)

  it('hands Escape to the layer only while it is the top one', () => {
    const handle = vi.fn()
    let top = false
    const listener = onEscapeWhenTop(() => top, handle)

    listener(press('Escape'))
    top = true
    listener(press('ArrowDown'))
    listener(press('Escape'))
    expect(keysHandled(handle)).toEqual(['Escape'])
  })

  it('hands every key to the layer only while it is the top one', () => {
    const handle = vi.fn()
    let top = false
    const listener = whenTopLayer(() => top, handle)

    listener(press('ArrowDown'))
    top = true
    listener(press('ArrowDown'))
    listener(press('Enter'))
    expect(keysHandled(handle)).toEqual(['ArrowDown', 'Enter'])
  })
})
