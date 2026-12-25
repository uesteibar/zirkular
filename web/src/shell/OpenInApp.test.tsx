// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, useNavigate } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { OpenInApp } from './OpenInApp'

let root: Root
let host: HTMLElement
let go: ReturnType<typeof useNavigate>

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  vi.stubGlobal('navigator', { userAgent: 'Mozilla/5.0 (Linux; Android 10; K) Mobile' })
  vi.stubGlobal('matchMedia', () => ({ matches: false }))
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.unstubAllGlobals()
})

function Page() {
  go = useNavigate()
  return (
    <>
      <input type="email" autoFocus />
      <input type="checkbox" />
      <div contentEditable suppressContentEditableWarning tabIndex={0} />
    </>
  )
}

const open = (pathname: string) =>
  act(() =>
    root.render(
      <MemoryRouter initialEntries={[pathname]}>
        <Page />
        <OpenInApp />
      </MemoryRouter>,
    ),
  )
const link = () => host.querySelector('a')
const at = (selector: string) => host.querySelector<HTMLElement>(selector)!

describe('the Open in app pill', () => {
  beforeEach(() => open('/home/issue/ZIR-1'))

  it('is a real link into the app', () => {
    expect(link()!.textContent).toBe('Open in app')
    expect(link()!.getAttribute('href')).toMatch(/^intent:\/\/w\/home\/issue\/ZIR-1#Intent;/)
  })

  it('stays away once closed', async () => {
    act(() => host.querySelector<HTMLButtonElement>('button[aria-label="Close"]')!.click())
    expect(link()).toBeNull()
    await act(async () => go('/home/issue/ZIR-1?x=1'))
    expect(link()).toBeNull()
  })

  it('goes when the reader moves on, and does not return', async () => {
    await act(async () => go('/home/my'))
    await act(async () => go(-1))
    expect(link()).toBeNull()
  })

  it('is not hidden by a field focused by the page itself, which brings no keyboard up', () => {
    expect(document.activeElement).toBe(at('input[type="email"]'))
    expect(link()).not.toBeNull()
  })

  it('hides once that field is touched, and returns when it is left', () => {
    act(() => void at('input[type="email"]').dispatchEvent(new Event('pointerdown', { bubbles: true })))
    expect(link()).toBeNull()
    act(() => at('input[type="email"]').blur())
    expect(link()).not.toBeNull()
  })

  it('hides while an editor has the focus, not a checkbox', () => {
    act(() => at('input[type="checkbox"]').focus())
    expect(link()).not.toBeNull()
    act(() => at('[contenteditable]').focus())
    expect(link()).toBeNull()
  })
})
