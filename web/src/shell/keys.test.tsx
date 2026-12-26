// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Workspace } from '../api'
import type { AgentRequest } from '../replica/types'
import { installLayers } from '../ui/layers'
import { useUi } from '../ui/state'
import { useFlow, useFlowKeys } from '../views/decision/flow'
import { useGroupKeys } from '../views/inboxGroup/shared'
import { useAppWindow } from './appWindow'
import { useGlobalKeys } from './keys'
import { setNavigator } from './navigator'
import { useWorkspaces } from './workspaces'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: [] })
const home = workspace('w1', 'home')
const lab = workspace('w2', 'lab')

const request = {
  id: 'r1',
  title: 'Which one?',
  state: 'pending',
  blocks: [{ type: 'choice', id: 'pick', options: [{ id: 'a', label: 'A' }, { id: 'b', label: 'B' }] }],
} as unknown as AgentRequest

const menuOpened = vi.hoisted(() => vi.fn())
vi.mock('./issueMenus', async (actual) => ({ ...(await actual<object>()), openIssueMenu: menuOpened }))

const answered = vi.fn()
const picked = vi.fn()
const went = vi.fn()

/** A page that waits for an answer, by the keys of a decision and by those of the Inbox's form. */
function Asking() {
  useGlobalKeys()
  useFlowKeys(useFlow(request, answered), {})
  useGroupKeys({ move: () => {}, digit: picked })
  return (
    <>
      <input />
      <div className="palette" role="dialog" aria-modal="true" />
    </>
  )
}

const internals = window as unknown as { __TAURI_INTERNALS__?: { invoke: () => Promise<unknown> } }
const inApp = (os: 'mac' | 'linux') => {
  internals.__TAURI_INTERNALS__ = { invoke: () => Promise.resolve(null) }
  useAppWindow.setState({ os })
}

let root: Root
let host: HTMLElement

const press = (key: string, more: KeyboardEventInit = {}, on: Element = document.body) => {
  const e = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...more })
  act(() => void on.dispatchEvent(e))
  return e
}
const places = () => went.mock.calls.map(([to]) => to)

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  window.history.replaceState(null, '', '/home/members')
  useWorkspaces.setState({ list: [home, lab], open: home.id })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() =>
    root.render(
      <MemoryRouter>
        <Asking />
      </MemoryRouter>,
    ),
  )
  setNavigator(went)
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  delete internals.__TAURI_INTERNALS__
  useAppWindow.setState({ os: null })
  useUi.setState({ palette: false })
  vi.clearAllMocks()
})

describe('G and then a digit', () => {
  it('opens that workspace, and does not answer the request on the page', () => {
    press('g')
    press('2')
    expect(places()).toEqual(['/lab/members'])
    expect(answered).not.toHaveBeenCalled()
    expect(picked).not.toHaveBeenCalled()
  })

  it('answers nothing either when no other workspace has that place', () => {
    for (const digit of ['1', '3']) {
      press('g')
      press(digit)
    }
    expect(places()).toEqual([])
    expect(answered).not.toHaveBeenCalled()
    expect(picked).not.toHaveBeenCalled()
  })

  it('goes by the key itself where a digit needs Shift', () => {
    press('g')
    press('é', { code: 'Digit2' })
    expect(places()).toEqual(['/lab/members'])
  })

  it('leaves a digit alone to the request', () => {
    press('2')
    expect(places()).toEqual([])
    expect(answered).toHaveBeenCalledTimes(1)
    expect(picked).toHaveBeenCalledWith(2)
  })
})

describe('Cmd or Ctrl and a digit', () => {
  it.each([
    ['mac', { metaKey: true }, { ctrlKey: true }],
    ['linux', { ctrlKey: true }, { metaKey: true }],
  ] as const)('opens that workspace in the %s app, also while typing and over the finder', (os, held, other) => {
    inApp(os)
    expect(press('2', held, host.querySelector('input')!).defaultPrevented).toBe(true)
    act(() => useUi.setState({ palette: true }))
    press('2', held)
    expect(places()).toEqual(['/lab/members', '/lab/members'])

    press('2', other)
    press('2', { ...held, shiftKey: true })
    press('2', { ...held, repeat: true })
    press('3', held)
    expect(places()).toHaveLength(2)
  })

  it('goes by the key itself where a digit needs Shift', () => {
    inApp('mac')
    press('é', { metaKey: true, code: 'Digit2' })
    expect(places()).toEqual(['/lab/members'])
  })

  it('does not leave a dialog behind, with what was typed in it', () => {
    inApp('mac')
    const dialog = host.appendChild(document.createElement('div'))
    dialog.setAttribute('aria-modal', 'true')
    press('2', { metaKey: true })
    expect(places()).toEqual([])
  })

  it('is left to a browser', () => {
    expect(press('2', { metaKey: true }).defaultPrevented).toBe(false)
    expect(press('2', { ctrlKey: true }).defaultPrevented).toBe(false)
    expect(places()).toEqual([])
  })
})

describe('the board', () => {
  const card = (key: string) => `<div class="kcard" tabindex="0" data-key="${key}"><button id="b-${key}">s</button></div>`
  const clicked = vi.fn()
  let board: HTMLElement

  beforeEach(() => {
    board = host.appendChild(document.createElement('div'))
    board.className = 'content'
    board.innerHTML = `<div class="bgrid"><div class="kcell" data-lane="all" data-status="todo">${card('A-1')}${card('A-2')}</div>
      <div class="kcell" data-lane="all" data-status="done">${card('A-3')}</div></div>`
    host.querySelector('.palette')!.removeAttribute('aria-modal')
    board.addEventListener('click', (e) => clicked((e.target as HTMLElement).dataset.key))
  })

  const on = () => (document.activeElement as HTMLElement).dataset.key

  it('moves the focus by J, K and the arrows, and opens the focused card', () => {
    press('j')
    expect(on()).toBe('A-1')
    press('ArrowDown', {}, document.activeElement!)
    expect(on()).toBe('A-2')
    press('ArrowRight', {}, document.activeElement!)
    expect(on()).toBe('A-3')
    press('ArrowLeft', {}, document.activeElement!)
    press('k', {}, document.activeElement!)
    expect(on()).toBe('A-1')
    press('Enter', {}, document.activeElement!)
    expect(clicked.mock.calls).toEqual([['A-1']])
  })

  const card$ = (key: string) => board.querySelector<HTMLElement>(`.kcard[data-key="${key}"]`)!
  const move = (on: Element) => act(() => void on.dispatchEvent(new Event('pointermove', { bubbles: true })))
  /** The card S acts on. */
  const acted = () => {
    menuOpened.mockClear()
    press('s', {}, document.activeElement!)
    return menuOpened.mock.calls[0]?.[1]
  }

  it('gives the property keys to what was done last: a mouse move or a focus', () => {
    act(() => card$('A-1').focus())
    move(card$('A-2'))
    expect(acted()).toBe('A-2')
    act(() => card$('A-3').focus())
    expect(acted()).toBe('A-3')
    // A board that scrolls under a still mouse says "over", and is not a move.
    act(() => void card$('A-2').dispatchEvent(new MouseEvent('mouseover', { bubbles: true })))
    expect(acted()).toBe('A-3')
  })

  it('follows the mouse after a layer closed by mouse gave a card the focus back', async () => {
    host.querySelector('.palette')!.removeAttribute('role')
    const uninstall = installLayers()
    const chip = board.querySelector<HTMLElement>('#b-A-1')!
    // The observer runs as a microtask and queues the return as a timer: ours is queued behind both.
    const settle = () =>
      act(async () => {
        await Promise.resolve()
        await new Promise<void>((done) => setTimeout(done))
      })
    const openAndClose = async (meanwhile: () => void) => {
      const layer = document.createElement('div')
      layer.setAttribute('role', 'menu')
      layer.innerHTML = '<button>row</button>'
      act(() => void chip.dispatchEvent(new Event('pointerdown', { bubbles: true })))
      act(() => chip.focus())
      document.body.appendChild(layer)
      await settle()
      act(() => (layer.firstElementChild as HTMLElement).focus())
      meanwhile()
      layer.remove()
      await settle()
      expect(document.activeElement).toBe(chip)
    }

    await openAndClose(() => {})
    move(card$('A-2'))
    expect(acted()).toBe('A-2')
    // The mouse is already elsewhere when the focus comes back.
    await openAndClose(() => move(card$('A-3')))
    expect(acted()).toBe('A-3')
    uninstall()
  })

  it('leaves Enter on a control to that control', () => {
    press('j')
    const button = board.querySelector<HTMLElement>('#b-A-1')!
    button.focus()
    press('Enter', {}, button)
    expect(clicked).not.toHaveBeenCalled()
  })
})

describe('Escape on an issue page', () => {
  let at = ''
  function Where() {
    at = useLocation().pathname
    return null
  }

  it('belongs to an open dialog, and leaves the page only without one', () => {
    act(() => root.unmount())
    root = createRoot(host)
    act(() =>
      root.render(
        <MemoryRouter initialEntries={['/home/issue/A-1']}>
          <Asking />
          <Where />
        </MemoryRouter>,
      ),
    )
    host.querySelector('.palette')!.removeAttribute('aria-modal')
    const dialog = host.appendChild(document.createElement('div'))
    dialog.setAttribute('aria-modal', 'true')
    press('Escape')
    expect(at).toBe('/home/issue/A-1')
    dialog.remove()
    press('Escape')
    expect(at).not.toBe('/home/issue/A-1')
  })
})
