// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { AgentRequest } from '../replica/types'
import { installLayers } from '../ui/layers'
import { useUi } from '../ui/state'
import { useFlow, useFlowKeys } from '../views/decision/flow'
import { useGlobalKeys } from './keys'
import { setNavigator } from './navigator'
import { ShortcutsDialog } from './ShortcutsDialog'

/** A pending approval, the first thing the keys of a decision act on. */
const approval = {
  id: 'r2',
  title: 'Deploy?',
  state: 'pending',
  blocks: [{ type: 'approval', id: 'approval' }],
} as unknown as AgentRequest

const approve = vi.fn()
const answered = vi.fn()
const went = vi.fn()
/** A key listener on the window and on the document, the two places the page's own listeners sit. */
const reached = vi.fn()

/** A decision page with the app's global keys, mounted the way the Shell mounts the dialog. */
function Page() {
  useGlobalKeys()
  const flow = useFlow(approval, answered)
  useFlowKeys({ ...flow, decide: approve }, {})
  const open = useUi((s) => s.shortcuts)
  return <>{open && <ShortcutsDialog />}</>
}

let root: Root
let host: HTMLElement
let undoLayers: () => void

const press = (key: string, more: KeyboardEventInit = {}) =>
  act(() => void document.body.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...more })))
const open = () => act(() => useUi.setState({ shortcuts: true }))

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  window.history.replaceState(null, '', '/home/decisions')
  undoLayers = installLayers()
  window.addEventListener('keydown', reached)
  document.addEventListener('keydown', reached)
  setNavigator(went)
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() =>
    root.render(
      <MemoryRouter>
        <Page />
      </MemoryRouter>,
    ),
  )
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  undoLayers()
  window.removeEventListener('keydown', reached)
  document.removeEventListener('keydown', reached)
  useUi.setState({ shortcuts: false, palette: false, newIssue: null })
  vi.clearAllMocks()
})

describe('the Keyboard shortcuts dialog', () => {
  it('is the control for the page: without the dialog, a key reaches the page and acts', () => {
    press('c')
    expect(reached).toHaveBeenCalled()
    expect(useUi.getState().newIssue).not.toBeNull()
  })

  it('lets no key act on the page behind it', () => {
    open()
    for (const key of ['a', 'c', 'e', 'g', 'd']) press(key)
    expect(approve).not.toHaveBeenCalled()
    expect(useUi.getState().newIssue).toBeNull()
    expect(went).not.toHaveBeenCalled()
  })

  it('lets no key reach a listener on the window or the document', () => {
    open()
    press('a')
    press('c')
    expect(reached).not.toHaveBeenCalled()
  })

  it('closes on Escape, and Escape does not reach the page', () => {
    open()
    press('Escape')
    expect(useUi.getState().shortcuts).toBe(false)
    expect(reached).not.toHaveBeenCalled()
  })

  it('closes from its scrim and from its esc control', () => {
    open()
    act(() => document.querySelector<HTMLElement>('.scrim')!.click())
    expect(useUi.getState().shortcuts).toBe(false)

    open()
    act(() => document.querySelector<HTMLElement>('.shortcuts [aria-label="Close"]')!.click())
    expect(useUi.getState().shortcuts).toBe(false)
  })

  it('gives way to the palette on Cmd+K or Ctrl+K', () => {
    open()
    press('k', { metaKey: true })
    expect(useUi.getState().palette).toBe(true)
    expect(useUi.getState().shortcuts).toBe(false)
  })
})
