// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { resetToasts, showToast } from './toast'
import { ToastView } from './toast-view'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

let host: HTMLElement
let root: Root
beforeEach(() => {
  vi.useFakeTimers()
  window.matchMedia = () => ({ matches: false }) as MediaQueryList
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() => root.render(<><main id="main"><button id="from">from</button></main><ToastView /></>))
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  resetToasts()
  vi.useRealTimers()
})

const undos = () => [...host.querySelectorAll<HTMLButtonElement>('.toast button:not(:disabled)')]

describe('the keyboard', () => {
  it('goes to the next Undo after one is pressed, then back where it came from', () => {
    const first = vi.fn()
    act(() => {
      showToast('a', 'check', first)
      showToast('b', 'check', () => {})
    })
    host.querySelector<HTMLElement>('#from')!.focus()
    act(() => undos()[0]!.focus())
    // Enter on a button clicks it with no pointer: `detail` 0.
    act(() => undos()[0]!.click())
    expect(first).toHaveBeenCalledOnce()
    expect(document.activeElement).toBe(undos()[0])
    act(() => undos()[0]!.click())
    expect(document.activeElement).toBe(host.querySelector('#from'))
  })
})
