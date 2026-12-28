// @vitest-environment jsdom
import { act, type ReactNode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SERVER_UNREACHABLE, type Workspace } from '../api'
import { useReplica } from '../replica/store'
import { installLayers } from '../ui/layers'
import { closeMenu, filterItems, useMenu } from '../ui/menu'
import { PopoverButton } from '../ui/popover'
import { useUi } from '../ui/state'
import { startAppWindow } from './appWindow'
import { Frame } from './Frame'
import { setNavigator } from './navigator'
import { SIDEBAR_RAIL_WIDTH } from './sidebarWidth'
import { Topbar } from './Topbar'
import { useWaiting } from './waiting'
import { useWorkspaces } from './workspaces'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: [] })
const home = workspace('w1', 'home')
const lab = workspace('w2', 'lab')

const five = ['a', 'b', 'c', 'd', 'e'].map((slug) => workspace(slug, slug))

const DESKTOP = 1024
const PHONE = 760

let root: Root
let host: HTMLElement
/** Whoever asked to hear of a window that gets as narrow as a phone, or wider. */
let resized: Set<() => void>

function setWidth(px: number) {
  window.innerWidth = px
  resized.forEach((tell) => tell())
}

/** The page of `here`, for someone who is in these workspaces. */
function draw(list: Workspace[], { here = home, page = <p>The page</p> as ReactNode } = {}) {
  useWorkspaces.setState({ list, open: here.id })
  act(() =>
    root.render(
      <BrowserRouter>
        <Frame workspace={here}>{page}</Frame>
      </BrowserRouter>,
    ),
  )
}

const bar = () => host.querySelector('.bar')
const squares = () => host.querySelector('nav[aria-label="Workspaces"]')
const tiles = () => [...(squares()?.querySelectorAll('button') ?? [])]
const names = () => tiles().map((b) => b.getAttribute('aria-label'))
const tile = (name: string) => tiles().find((b) => b.getAttribute('aria-label') === name)!
const click = (el: Element) => act(() => el.dispatchEvent(new MouseEvent('click', { bubbles: true })))

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  window.history.replaceState(null, '', '/home/project/p1/board')
  useReplica.setState({ phase: 'ready', error: null })
  resized = new Set()
  vi.stubGlobal('matchMedia', () => ({
    matches: false,
    addEventListener: (_: string, tell: () => void) => resized.add(tell),
    removeEventListener: (_: string, tell: () => void) => resized.delete(tell),
  }))
  window.innerWidth = DESKTOP
  // jsdom scrolls nothing.
  HTMLElement.prototype.scrollIntoView = () => {}
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  closeMenu()
  useMenu.setState({ lastClosed: null })
  useWaiting.setState({ rows: [] })
  useUi.setState({ sideRail: false })
  vi.unstubAllGlobals()
})

describe('the workspaces in the bar', () => {
  it('are there for more than one, in the order of the list', () => {
    draw([home])
    expect(squares()).toBeNull()

    draw([lab, home])
    expect(bar()!.contains(squares())).toBe(true)
    expect(names()).toEqual(['lab', 'home'])
    expect(tiles().map((b) => b.getAttribute('aria-current'))).toEqual([null, 'true'])
  })

  it('stay the same ones while the next workspace loads, and leave with the bar when it cannot', () => {
    draw([home, lab])
    const before = tiles()
    act(() => useReplica.setState({ phase: 'loading' }))
    expect(tiles()).toEqual(before)

    act(() => useReplica.setState({ phase: 'failed' }))
    expect(bar()).toBeNull()
    expect(host.textContent).toContain('The page')
  })

  it('stay when the next one cannot be read for want of the server, so there is a way back', () => {
    const went = vi.fn()
    setNavigator(went)
    draw([...five, home])
    act(() => useReplica.setState({ phase: 'failed', error: SERVER_UNREACHABLE }))
    expect(names()).toEqual(['a', 'b', 'c', 'd', 'home', '1 more workspace'])

    click(tile('home'))
    expect(document.querySelector('.menu')).toBeNull()
    click(tile('1 more workspace'))
    click(document.querySelector('.menu .mi')!)
    expect(went.mock.calls).toEqual([['/e/my']])
  })

  it('leave nothing in the bar for want of the server when there is no other to go to', () => {
    draw([home])
    act(() => useReplica.setState({ phase: 'failed', error: SERVER_UNREACHABLE }))
    expect(bar()).toBeNull()
  })

  it('say how much is new in the others, and nothing about the one on screen', () => {
    const waiting = { role: 'owner', pending: 1 } as const
    useWaiting.setState({ rows: [{ ...waiting, slug: 'home', name: 'home', unread: 4 }, { ...waiting, slug: 'lab', name: 'lab', unread: 2 }] })
    draw([home, lab])
    expect(names()).toEqual(['home', 'lab, 3 new'])
  })

  it('tell the name, the key and what is new to someone who points at one', () => {
    vi.useFakeTimers()
    useWaiting.setState({ rows: [{ role: 'owner', slug: 'lab', name: 'lab', pending: 2, unread: 0 }] })
    draw([home, lab])
    act(() => {
      tile('lab, 2 new').dispatchEvent(new MouseEvent('mouseover', { bubbles: true }))
      vi.runAllTimers()
    })
    const tip = document.querySelector('[role="tooltip"]')!
    expect([...tip.childNodes].map((n) => n.textContent)).toEqual(['lab', 'G then 2', '2 new'])
    vi.useRealTimers()
  })

  it('open another workspace on the same kind of page, and the menu of the one on screen', () => {
    const went = vi.fn()
    draw([home, lab])
    setNavigator(went)

    click(tile('lab'))
    expect(went.mock.calls).toEqual([['/lab/my']])
    click(tile('home'))
    expect(went).toHaveBeenCalledTimes(1)
    const rows = useMenu.getState().menu!.items.map((x) => x.label)
    expect(rows[0]).toBe('Workspace settings')
    expect(rows.at(-1)).toBe('Create a workspace')
  })
})

describe('more than five workspaces', () => {
  const news = (slug: string, unread: number) => ({ role: 'owner', slug, name: slug, unread, pending: 0 }) as const
  const more = () => tiles().at(-1)!
  const rows = () => filterItems(useMenu.getState().menu!, '')

  it('are five squares and how many more there are, the open one always among the five', () => {
    draw([home, ...five])
    expect(names()).toEqual(['home', 'a', 'b', 'c', 'd', '1 more workspace'])

    draw([...five, lab, home])
    expect(names()).toEqual(['a', 'b', 'c', 'd', 'home', '2 more workspaces'])
    expect(more().textContent).toBe('+2')
    expect(tile('home').getAttribute('aria-current')).toBe('true')

    draw([home, ...five.slice(1)])
    expect(names()).toEqual(['home', 'b', 'c', 'd', 'e'])
  })

  it('keep each its key, which is its place in the whole list', () => {
    draw([...five, lab, home])
    expect(tile('home').dataset.tipKey).toBe('G then 7')
    click(more())
    expect(rows().map((x) => [x.label, x.hint])).toEqual([['e', 'G then 5'], ['lab', 'G then 6']])
  })

  it('show what is new in the hidden ones on the last button, and in its menu while it is open', () => {
    const went = vi.fn()
    setNavigator(went)
    useWaiting.setState({ rows: [news('a', 1)] })
    draw([...five, lab, home])
    const dot = () => more().querySelector('.w-dot')!.classList.contains('show')
    expect(dot()).toBe(false)

    click(more())
    act(() => useWaiting.setState({ rows: [news('a', 1), news('lab', 3)] }))
    expect(dot()).toBe(true)
    expect(more().getAttribute('aria-label')).toBe('2 more workspaces, 3 new')
    expect(rows().map((x) => x.count)).toEqual([undefined, 3])
    expect(document.querySelector('.menu')!.textContent).toContain('3')

    act(() => useMenu.getState().menu!.onPick(lab.id))
    expect(went.mock.calls).toEqual([['/lab/my']])
  })

  it('get the focus back when a menu of theirs closes', async () => {
    const uninstall = installLayers()
    // The observer of layers runs as a microtask and gives the focus back in a timer: this one is behind both.
    const settle = () =>
      act(async () => {
        await Promise.resolve()
        await new Promise((done) => setTimeout(done))
      })
    draw([...five, lab, home])
    for (const button of [tile('home'), more()]) {
      act(() => button.focus())
      click(button)
      await settle()
      act(() => (document.activeElement as HTMLElement).blur())
      act(() => closeMenu())
      await settle()
      expect(document.activeElement).toBe(button)
    }
    uninstall()
  })
})

describe('the title of a page', () => {
  const pick = vi.fn()
  const page = (
    <main className="main" id="main">
      <Topbar
        back="/home/my"
        crumbs={
          <>
            <b>Kitchen</b>
            <button onClick={pick}>More</button>
          </>
        }
        right={
          <PopoverButton icon="sliders-horizontal" label="Display" title="Display">
            {() => <p>How the page looks</p>}
          </PopoverButton>
        }
      />
      <p>The page</p>
    </main>
  )
  const main = () => host.querySelector('main')!
  const crumbs = () => [...host.querySelectorAll('nav[aria-label="Breadcrumb"]')]
  const button = (name: string) => [...host.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent) === name)!

  it('is in the bar with its controls, and in the page on a phone, whichever way the window goes', () => {
    draw([home, lab], { page })
    const inBar = () => {
      expect(crumbs().map((c) => bar()!.contains(c))).toEqual([true])
      expect(bar()!.contains(button('Display'))).toBe(true)
      expect(main().textContent).toBe('The page')
    }
    inBar()
    pick.mockClear()
    click(button('More'))
    expect(pick).toHaveBeenCalledTimes(1)

    act(() => setWidth(PHONE))
    expect(crumbs().map((c) => main().contains(c))).toEqual([true])
    expect(main().contains(button('Display'))).toBe(true)
    expect(main().querySelector('a[aria-label="Back"]')).not.toBeNull()

    act(() => setWidth(DESKTOP))
    inBar()
  })

  it('leaves the bar with its page', () => {
    draw([home], { page })
    draw([home])
    expect(crumbs()).toEqual([])
    expect(bar()!.textContent).not.toContain('Kitchen')
  })

  it('has the width of the sidebar to follow, folded or not', () => {
    draw([home], { page })
    const side = () => (bar() as HTMLElement).style.getPropertyValue('--side-w')
    act(() => useUi.setState({ sideWidth: 300, sideRail: false }))
    expect(side()).toBe('300px')
    act(() => useUi.setState({ sideRail: true }))
    expect(side()).toBe(`${SIDEBAR_RAIL_WIDTH}px`)
  })

  describe('in an app whose window moves by the bar', () => {
    const app = window as unknown as { __ZIRKULAR_APP__?: unknown; __TAURI_INTERNALS__?: unknown }
    let calls: string[]
    let stop: () => void

    beforeEach(() => {
      calls = []
      app.__ZIRKULAR_APP__ = { topBar: 1, os: 'mac', fullscreen: false }
      app.__TAURI_INTERNALS__ = { invoke: async (command: string) => void calls.push(command) }
      stop = startAppWindow()
      draw([home, lab], { page })
      calls = []
    })
    afterEach(() => {
      stop()
      delete app.__ZIRKULAR_APP__
      delete app.__TAURI_INTERNALS__
    })

    /** What the window does for a drag from here, and then a double click. */
    function moved(on: Element) {
      calls = []
      const mouse = (to: EventTarget, type: string, clientX = 0) => act(() => void to.dispatchEvent(new MouseEvent(type, { bubbles: true, clientX })))
      mouse(on, 'pointerdown')
      mouse(window, 'pointermove', 40)
      mouse(window, 'pointerup', 40)
      mouse(on, 'dblclick')
      return calls.filter((c) => c.endsWith('_window'))
    }

    it('moves it by the plain text of the title and the empty parts beside it, and by no control', () => {
      const BOTH = ['move_window', 'zoom_window']
      expect(moved(bar()!)).toEqual(BOTH)
      expect(moved(crumbs()[0]!)).toEqual(BOTH)
      expect(moved(crumbs()[0]!.querySelector('b')!)).toEqual(BOTH)
      for (const control of [button('More'), button('Display').firstElementChild!, tile('lab').firstElementChild!, bar()!.querySelector('.find span')!])
        expect(moved(control)).toEqual([])
    })

    it('does not move it by a panel that a button of the bar opened', () => {
      click(button('Display'))
      const panel = document.querySelector('[role="dialog"]')!
      expect(bar()!.contains(panel)).toBe(false)
      expect(moved(panel)).toEqual([])
    })
  })
})
