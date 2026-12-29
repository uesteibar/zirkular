// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { closeMenu, useMenu, type MenuConfig } from '../../ui/menu'
import { HIDDEN } from '../getStarted'
import { NavigatorBridge } from '../navigator'
import { Tabbar } from '../Sidebar'
import { markKey } from '../useGetStarted'
import { useWorkspaces } from '../workspaces'
import { SetUpHost } from './SetUp'
import { IN, NEW, board, sees, stage, useHome, wait } from './stage'

vi.mock('../../ui/state', async (original) => ({ ...(await original<object>()), reducedMotion: () => true }))

const PHONE_WINDOW = 390
const DESKTOP_WINDOW = 1400
const WELCOME = 'Welcome, Nora. Who sets up your workspace?'

let root: Root
let host: HTMLElement
let at = ''
let copied: string[] = []

/** jsdom matches no media query: the window is as wide as the test says, and tells when that changes. */
const widthListeners = new Set<() => void>()
const fakeWidth = () => {
  window.innerWidth = PHONE_WINDOW
  window.matchMedia = ((query: string) => ({
    matches: query.startsWith('(max-width') && window.innerWidth === PHONE_WINDOW,
    addEventListener: (_: string, listener: () => void) => widthListeners.add(listener),
    removeEventListener: (_: string, listener: () => void) => widthListeners.delete(listener),
  })) as unknown as typeof window.matchMedia
}
const resize = (width: number) =>
  act(async () => {
    window.innerWidth = width
    widthListeners.forEach((listener) => listener())
  })

function Where() {
  at = useLocation().pathname
  return null
}
const mount = (path = '/home/decisions') =>
  act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <MemoryRouter initialEntries={[path]}>
        <NavigatorBridge />
        <Where />
        <SetUpHost />
        <main id="main">
          <button>Under the page</button>
        </main>
        <Tabbar />
      </MemoryRouter>,
    )
  })
const unmount = () =>
  act(async () => {
    root.unmount()
    host.remove()
  })
const reload = async (path?: string) => {
  await unmount()
  useMenu.setState({ menu: null, lastClosed: null })
  await mount(path)
}

const page = () => host.querySelector<HTMLElement>('section[aria-label="Get started"]')
const heading = () => page()?.querySelector('h2')?.textContent
const button = (name: string) => [...document.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent)?.trim().startsWith(name))
const click = (name: string) => act(async () => button(name)!.click())

const moreTab = () => host.querySelector<HTMLButtonElement>('nav.tabbar button')!
const rowsOf = (menu: MenuConfig) => menu.itemsNow?.('') ?? menu.items
const openMore = async () => {
  await act(async () => moreTab().click())
  return rowsOf(useMenu.getState().menu!)
}
const pick = (label: string) =>
  act(async () => {
    const menu = useMenu.getState().menu!
    menu.onPick(rowsOf(menu).find((item) => item.label === label)!.id)
    closeMenu()
  })
const tab = (name: string) => act(async () => [...host.querySelectorAll<HTMLAnchorElement>('nav.tabbar a')].find((a) => a.textContent!.trim() === name)!.click())

beforeEach(async () => {
  fakeWidth()
  copied = stage().copied
})
afterEach(async () => {
  await unmount()
  widthListeners.clear()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('who gets the page on a phone', () => {
  it('is the owner of an empty workspace, at once, with what is under it out of reach', async () => {
    await mount()
    expect(heading()).toBe(WELCOME)
    expect(document.activeElement).toBe(page()!.querySelector('h2'))
    expect(host.querySelector('#main')!.hasAttribute('inert')).toBe(true)
    expect(host.querySelector('nav.tabbar')!.hasAttribute('inert')).toBe(false)
  })

  it.each([
    ['an invited person', 'member', NEW],
    ['an owner with a shared project', 'owner', [...NEW, 'bike_first']],
  ] as const)('%s keeps the three rows in More', async (_, role, names) => {
    useHome(role)
    board([...names])
    await mount()
    expect(page()).toBeNull()
    expect((await openMore()).map((item) => item.label).slice(0, 3)).toEqual(['Connect an agent', 'Create a shared project', 'Give it an issue'])
  })

  it('waits for the server, because an old copy may look empty', async () => {
    board(NEW, { caughtUp: false })
    await mount()
    expect(page()).toBeNull()
    await sees(NEW)
    expect(heading()).toBe(WELCOME)
  })
})

describe('Skip, Close and the row in More', () => {
  it('closes on Skip, and More has one row that brings it back', async () => {
    await mount()
    await click('Skip')
    expect(page()).toBeNull()
    expect(host.querySelector('#main')!.hasAttribute('inert')).toBe(false)
    expect(moreTab().querySelector('.ws-dot')).not.toBeNull()
    const items = await openMore()
    expect(items[0]).toMatchObject({ label: 'Get started', sub: 'Connect your agent', note: '0 of 4' })
    expect(items[1]!.divided).toBe(true)
    expect(items.map((item) => item.label)).not.toContain('Connect an agent')
    await pick('Get started')
    expect(heading()).toBe(WELCOME)
  })

  it('stays closed after a reload', async () => {
    await mount()
    await click('Skip')
    await reload()
    expect(page()).toBeNull()
    expect((await openMore())[0]!.label).toBe('Get started')
  })

  it('closes when another tab is tapped', async () => {
    await mount()
    await tab('My issues')
    expect(at).toBe('/home/my')
    expect(page()).toBeNull()
  })

  it('closes when another row of More is picked, and stays for the More tab itself', async () => {
    await mount()
    await openMore()
    expect(page()).not.toBeNull()
    await pick('Home settings')
    expect(page()).toBeNull()
  })

  it('keeps its row after the Hide of a computer, without opening by itself', async () => {
    localStorage.setItem(markKey(useWorkspaces.getState().open!, 'u1'), HIDDEN)
    await mount()
    expect(page()).toBeNull()
    expect((await openMore())[0]!.label).toBe('Get started')
  })
})

describe('one device, two sizes', () => {
  it('is the panel in a wide window, at the same step, and the page again in a narrow one', async () => {
    await mount()
    await click('Let your agent do it')
    await resize(DESKTOP_WINDOW)
    expect(page()).toBeNull()
    expect(host.querySelector('.su-panel h2')!.textContent).toBe('Paste this in your agent’s chat')
    await resize(PHONE_WINDOW)
    expect(heading()).toBe('Send this to your agent')
    expect(host.querySelector('.su-panel')).toBeNull()
  })

  it('stays closed in a narrow window when it was folded on the computer', async () => {
    board(IN)
    window.innerWidth = DESKTOP_WINDOW
    await mount()
    await click('Hide')
    await resize(PHONE_WINDOW)
    await wait(0)
    expect(page()).toBeNull()
  })
})
