// @vitest-environment jsdom
import { act, type ReactNode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Clamp } from './Clamp'

const LINE_PX = 20
const LINES = 16

// jsdom has no layout: the content's height and the line height are whatever the test says they are.
let contentPx = 0
let onResize: (() => void) | undefined
let roots: Root[] = []

class FakeResizeObserver {
  constructor(callback: () => void) {
    onResize = callback
  }
  observe() {}
  disconnect() {}
}

function render(children: ReactNode) {
  const host = document.createElement('div')
  document.body.append(host)
  const root = createRoot(host)
  roots.push(root)
  act(() => root.render(<Clamp lines={LINES}>{children}</Clamp>))
  return host
}

const box = (host: HTMLElement) => host.querySelector<HTMLElement>('.clamp-box')!
const control = (host: HTMLElement) => host.querySelector<HTMLButtonElement>('.clamp-ctl')!

beforeEach(() => {
  contentPx = 0
  onResize = undefined
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  Object.defineProperty(HTMLElement.prototype, 'offsetHeight', { configurable: true, get: () => contentPx })
  vi.stubGlobal('ResizeObserver', FakeResizeObserver)
  vi.spyOn(window, 'getComputedStyle').mockReturnValue({ lineHeight: `${LINE_PX}px` } as CSSStyleDeclaration)
  vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: false } as MediaQueryList)
})

afterEach(() => {
  for (const root of roots) act(() => root.unmount())
  roots = []
  document.body.innerHTML = ''
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('a description that has the focus', () => {
  it('grows with the text when it was short at the moment it got the focus', () => {
    contentPx = 200
    const host = render(<textarea aria-label="Description" />)

    act(() => host.querySelector('textarea')!.focus())
    contentPx = 400
    act(() => onResize?.())

    expect(box(host).style.maxHeight).toBe('')
    expect(control(host).textContent).toBe('Show less')
  })
})

describe('a long description nobody focused', () => {
  it('stays cut with "Read all"', () => {
    contentPx = 500
    const host = render(<p>long text</p>)

    expect(box(host).style.maxHeight).toBe(`${LINE_PX * LINES}px`)
    expect(control(host).textContent).toBe('Read all')
  })

  it('opens with its motion when the caret lands in it', () => {
    contentPx = 500
    const host = render(<textarea aria-label="Description" />)

    act(() => host.querySelector('textarea')!.focus())

    expect(box(host).style.maxHeight).toBe('500px')
    expect(box(host).classList.contains('moving')).toBe(true)
  })
})
