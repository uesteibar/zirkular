// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, UNREACHABLE, type Release } from '../api'
import { RETRY_MIN_MS } from '../retry'
import { useSession } from '../session'
import { QUIET_FOCUS_ATTR } from '../ui/layers'
import { closeMenu, useMenu } from '../ui/menu'
import { openMore } from './MoreTab'
import { AccountButton } from './Sidebar'
import { useWhatsNew } from './useWhatsNew'
import { WhatsNewHost } from './WhatsNew'

const YEAR = new Date().getFullYear()
const release = (version: string, titles: string[], fixes = true): Release => ({ version, date: `${YEAR}-12-28`, changes: titles.map((title) => ({ title, text: `${title}, in a line.` })), fixes })
const OLD = release('0.2.0', ['One command'])
const NOW = release('0.3.0', ['Dates', 'Repeats', 'Code'])
const NEXT = release('0.4.0', ['Views'], false)
const MAC = release('0.2.4', ['Clearer reminders'])
const FIXES = 'And a bunch of bug fixes.'
const ROW = 'What’s new'

type AppGlobals = { __ZIRKULAR_APP__?: { os: string; fullscreen: boolean; version?: string; releases?: Release[] } }
const globals = window as unknown as AppGlobals

let root: Root
let host: HTMLDivElement

/** A page load on this device: the memory is new, the storage is not. */
async function load(answer: Release[] | (() => Promise<{ releases: Release[] }>)) {
  act(() => root.unmount())
  root = createRoot(host)
  useWhatsNew.setState(useWhatsNew.getInitialState(), true)
  vi.spyOn(api, 'changelog').mockImplementation(typeof answer === 'function' ? answer : async () => ({ releases: answer }))
  await act(async () =>
    root.render(
      <MemoryRouter>
        <AccountButton active={false} />
        <WhatsNewHost />
      </MemoryRouter>,
    ),
  )
}
const signIn = () => {
  act(() => useSession.setState({ status: 'signed-out' }))
  act(() => useSession.setState({ status: 'signed-in' }))
}
const card = () => host.querySelector('section')
const panel = () => document.querySelector('[role="dialog"]')
const lines = (el: Element | null) => [...el!.querySelectorAll('h2, h3, b, span, p')].map((x) => x.textContent)
const click = (el: Element) => act(async () => void el.dispatchEvent(new MouseEvent('click', { bubbles: true })))
const button = (name: string, within: ParentNode) => [...within.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent) === name)!
const openCard = () => click(card()!.querySelector('button')!)
const menuRow = () => {
  act(() => host.querySelector<HTMLElement>('.account')!.click())
  return useMenu.getState().menu!.items.find((x) => x.label === ROW)
}
const pickRow = () => {
  const { id } = menuRow()!
  act(() => void useMenu.getState().menu!.onPick(id))
}

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  window.matchMedia ??= (() => ({ matches: false, addEventListener() {}, removeEventListener() {} })) as never
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(api, 'version').mockRejectedValue(new Error('not asked here'))
  useSession.setState({ status: 'signed-in', member: { id: 'm1', name: 'Mara' } as never })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  closeMenu()
  useMenu.setState({ lastClosed: null })
  localStorage.clear()
  delete globals.__ZIRKULAR_APP__
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('after an update of the server', () => {
  it('a card tells of it, once: opening it lists what is new', async () => {
    await load([NOW, OLD])
    expect(lines(card())).toEqual(['What’s new in Server 0.3.0', 'Dates', 'and 2 more changes'])

    await openCard()
    expect(card()).toBeNull()
    expect(lines(panel())).toEqual(['What’s new', 'Server 0.3.0 · Dec 28', 'Dates', 'Dates, in a line.', 'Repeats', 'Repeats, in a line.', 'Code', 'Code, in a line.', FIXES])

    await load([NOW, OLD])
    expect(card()).toBeNull()
  })

  it('the × of the card dismisses it, until the next release', async () => {
    await load([NOW])
    await click(button('Dismiss', card()!))
    expect([card(), panel()]).toEqual([null, null])
    await load([NOW])
    expect(card()).toBeNull()

    await load([NEXT, NOW])
    expect(lines(card())).toEqual(['What’s new in Server 0.4.0', 'Views', 'Views, in a line.'])
  })

  it('all that was missed is in the list, each release under its version', async () => {
    await load([OLD])
    await click(button('Dismiss', card()!))
    await load([NEXT, NOW, OLD])
    await openCard()
    expect([...panel()!.querySelectorAll('h3')].map((h) => h.textContent)).toEqual(['Server 0.4.0 · Dec 28', 'Server 0.3.0 · Dec 28'])
  })

  it('the list takes the focus without a ring, so that it shows none when it opens', async () => {
    await load([NOW, OLD])
    await openCard()
    const list = panel()!.querySelector('.wn-list')!
    expect([document.activeElement === list, list.hasAttribute(QUIET_FOCUS_ATTR)]).toEqual([true, true])
  })
})

describe('a fresh sign-in', () => {
  it('has seen all there is, and is told of the next release', async () => {
    signIn()
    await load([NOW, OLD])
    expect(card()).toBeNull()
    await load([NEXT, NOW, OLD])
    expect(lines(card())[0]).toBe('What’s new in Server 0.4.0')
  })

  it('counts from the first list that arrives, also after a load that got none', async () => {
    signIn()
    await load(async () => Promise.reject(new ApiError(500, 'internal', 'down')))
    await load([NOW])
    expect(card()).toBeNull()
  })

  it('in the Mac app has seen the news of the app too', async () => {
    globals.__ZIRKULAR_APP__ = { os: 'mac', fullscreen: false, version: MAC.version, releases: [MAC] }
    signIn()
    await load([NOW])
    expect(card()).toBeNull()
  })
})

describe('the row of the account menu', () => {
  it('opens the newest release, and the earlier ones on request', async () => {
    await load([NOW, OLD])
    await click(button('Dismiss', card()!))
    pickRow()
    expect([...panel()!.querySelectorAll('h3')].map((h) => h.textContent)).toEqual(['Server 0.3.0 · Dec 28'])

    await click(button('Earlier versions', panel()!))
    expect([...panel()!.querySelectorAll('h3')].map((h) => h.textContent)).toEqual(['Server 0.3.0 · Dec 28', 'Server 0.2.0 · Dec 28'])
    expect(button('Earlier versions', panel()!)).toBeUndefined()
    expect(panel()!.contains(document.activeElement)).toBe(true)
  })

  it('marks what is new as seen', async () => {
    await load([NOW])
    pickRow()
    expect(card()).toBeNull()
  })

  it('is in the More menu of a phone too', async () => {
    await load([NOW])
    act(() => openMore(host))
    const { items, onPick } = useMenu.getState().menu!
    act(() => void onPick(items.find((x) => x.label === ROW)!.id))
    expect(panel()!.textContent).toContain('Server 0.3.0')
  })

  it('is not there without a list', async () => {
    await load(async () => Promise.reject(new ApiError(404, 'not_found', 'no such page')))
    expect(menuRow()).toBeUndefined()
  })
})

describe('in the desktop app', () => {
  it('the Mac app adds its own releases', async () => {
    globals.__ZIRKULAR_APP__ = { os: 'mac', fullscreen: false, version: MAC.version, releases: [MAC] }
    await load([NOW])
    await openCard()
    expect([...panel()!.querySelectorAll('h3')].map((h) => h.textContent)).toEqual(['Server 0.3.0 · Dec 28', 'Mac app 0.2.4 · Dec 28'])

    globals.__ZIRKULAR_APP__.releases = [release('0.2.5', ['Quiet']), MAC]
    await load([NOW])
    expect(lines(card())).toEqual(['What’s new in Mac app 0.2.5', 'Quiet', 'Quiet, in a line.'])
  })

  it.each([
    ['a Linux app', { os: 'linux', fullscreen: false, version: '0.1.0', releases: [MAC] }],
    ['a Mac app from before the list', { os: 'mac', fullscreen: false }],
  ])('%s adds none', async (_, app) => {
    globals.__ZIRKULAR_APP__ = app
    await load([NOW])
    await openCard()
    expect(panel()!.textContent).not.toContain('Mac app')
  })
})

it('asks again until the server is reached', async () => {
  vi.useFakeTimers()
  let up = false
  await load(async () => (up ? { releases: [NOW] } : Promise.reject(new ApiError(0, UNREACHABLE, 'no line'))))
  expect(card()).toBeNull()
  up = true
  await act(() => vi.advanceTimersByTimeAsync(RETRY_MIN_MS))
  expect(card()).not.toBeNull()
})
