// @vitest-environment jsdom
import { act, type ReactElement } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useEscape } from './useEscape'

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

  it('leaves a key that a layer already took (prevented) to that layer', () => {
    const closed = vi.fn()
    const took = (e: KeyboardEvent) => e.preventDefault()
    document.addEventListener('keydown', took)
    mount(<Layer name="dialog" onClose={closed} />)

    escape()
    document.removeEventListener('keydown', took)
    expect(closed).not.toHaveBeenCalled()
  })
})
