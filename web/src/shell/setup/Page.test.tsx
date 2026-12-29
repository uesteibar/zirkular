// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { BrowserRouter, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../../api'
import { closeMenu, MenuHost, useMenu, type MenuConfig } from '../../ui/menu'
import { HIDDEN } from '../getStarted'
import { NavigatorBridge, goTo } from '../navigator'
import { Tabbar } from '../Sidebar'
import { markKey } from '../useGetStarted'
import { useToast } from '../../ui/toast'
import { useWorkspaces } from '../workspaces'
import { keep } from './device'
import { list } from './parity'
import { SetUpHost } from './SetUp'
import { ADDED, ASKED, CODE_MS, DONE, IN, NEW, SENT, TOO_LONG_MS, YES, board, sees, stage, useHome, wait } from './stage'

vi.mock('../../ui/state', async (original) => ({ ...(await original<object>()), reducedMotion: () => true }))

const PHONE_WINDOW = 390
const DESKTOP_WINDOW = 1400
const WELCOME = 'Welcome, Nora. Who sets up your workspace?'
const BOARD = '/home/project/p1'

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
    window.history.replaceState(null, '', path)
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <BrowserRouter>
        <NavigatorBridge />
        <Where />
        <SetUpHost />
        <main id="main">
          <button>Under the page</button>
          <input aria-label="Under the page" />
        </main>
        <Tabbar />
        <MenuHost />
      </BrowserRouter>,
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
/** A column of the board, which the steps may scroll to. */
const column = (status: string) => {
  const cell = document.body.appendChild(document.createElement('div'))
  cell.className = 'kcell'
  cell.dataset.status = status
  return (cell.scrollIntoView = vi.fn())
}
const CENTERED = { inline: 'center', block: 'nearest' }

const moreTab = () => host.querySelector<HTMLButtonElement>('nav.tabbar button')!
const rowsOf = (menu: MenuConfig) => menu.itemsNow?.('') ?? menu.items
const openMore = async () => {
  // The clock of a test stands still, and a menu that just closed does not open again at once.
  useMenu.setState({ lastClosed: null })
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
  Reflect.deleteProperty(navigator, 'share')
  document.querySelectorAll('[data-status]').forEach((el) => el.remove())
})

/** The phone's sheet: it sends, or they close it without sending. */
const shares = (end: 'sends' | 'closed') => {
  const share = vi.fn(async (_: ShareData) => {
    if (end === 'closed') throw new DOMException('closed', 'AbortError')
  })
  Object.defineProperty(navigator, 'share', { configurable: true, value: share })
  return share
}
const type = (text: string) =>
  act(async () => {
    const input = page()!.querySelector('input')!
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, text)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
const enter = () => act(async () => page()!.querySelector('form')!.requestSubmit())
const go = (to: string) => act(async () => goTo(to))
const text = () => page()!.textContent
/** The row of More: the step that is next and how many are done. Picking it opens the page. */
const moreRow = async () => {
  const { sub, note } = (await openMore())[0]!
  await pick('Get started')
  return { sub, note }
}
const hasDot = () => !!moreTab().querySelector('.ws-dot')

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

  it('takes the focus to its heading when it comes, and leaves it on the More tab when it goes', async () => {
    await mount()
    await click('Skip')
    expect(document.activeElement).toBe(moreTab())
    await openMore()
    await pick('Get started')
    expect(document.activeElement).toBe(page()!.querySelector('h2'))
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

describe('the line', () => {
  const toLine = async () => {
    await mount()
    await click('Let your agent do it')
    await wait(0)
  }

  it('goes through the sheet of the phone, as text only, and then waits', async () => {
    const share = shares('sends')
    await toLine()
    await click('Share')
    expect(share).toHaveBeenCalledWith({ text: expect.stringContaining('/start/CODE-1 and do') })
    expect(text()).toContain('Waiting for your agent')
    expect(text()).toContain('You can close this page')
  })

  it('is as before when the sheet closes without sending', async () => {
    shares('closed')
    await toLine()
    await click('Share')
    expect(text()).not.toContain('Waiting for your agent')
    expect(button('Back')).toBeDefined()
    expect(useToast.getState().toasts).toEqual([])
  })

  it('is copied by the main button where the browser has no sheet', async () => {
    await toLine()
    expect(button('Share')).toBeUndefined()
    expect(button('Copy')!.classList).toContain('primary')
    await click('Copy')
    expect(copied[0]).toContain('/start/CODE-1 and do')
    expect(text()).toContain('Waiting for your agent')
  })

  it('is new when the first one ran out while they were away, and says to send it again', async () => {
    shares('sends')
    await toLine()
    await click('Share')
    await act(async () => {
      vi.setSystemTime(Date.now() + CODE_MS + 1_000)
      document.dispatchEvent(new Event('visibilitychange'))
    })
    expect(text()).toContain('The first line ran out.')
    expect(text()).toContain('CODE-2')
  })

  it('says that none could be made, and tries again', async () => {
    vi.mocked(api.createConnectCode).mockRejectedValueOnce(new Error('offline'))
    await toLine()
    expect(button('Copy')).toBeUndefined()
    await click('Try again')
    await wait(0)
    expect(text()).toContain('CODE-1')
  })
})

describe('the steps, to the end', () => {
  it('brings an agent from the first question to the first issue done', async () => {
    shares('sends')
    await mount()
    await click('Let your agent do it')
    await wait(0)
    await click('Share')
    await sees(['personal', 'lark'])
    expect(text()).toContain('Lark is here.')
    await sees(ASKED)
    expect(heading()).toBe('Pick your first issues')
    await click('Open Inbox')
    expect(page()).toBeNull()

    await go('/home/decisions/r1')
    await sees(SENT, { before: ASKED })
    expect(at).toBe('/home/decisions/r1')
    // A phone stays on the answered question: once the Undo is gone, there is nothing left to read there.
    await sees(SENT)
    expect(at).toBe(BOARD)

    await sees([...ADDED, 'rule'])
    expect(hasDot()).toBe(true)
    expect(await moreRow()).toEqual({ sub: 'Should Lark pick up issues on its own?', note: '2 of 4' })
    expect(heading()).toBe('Should Lark pick up issues on its own?')
    await click('Open the question')
    expect(at).toBe('/home/decisions/r2')
    expect(page()).toBeNull()

    await sees([...YES, 'setup_done', 'two_auto'])
    await sees([...YES, 'setup_done', 'two_review', 'check'])
    expect(await moreRow()).toMatchObject({ note: '3 of 4' })
    await click('Open the question')
    expect(at).toBe('/home/decisions/r3')

    await sees(DONE)
    expect(await moreRow()).toEqual({ sub: 'You are set up', note: '4 of 4' })
    expect(heading()).toBe('You are set up')
    expect(text()).toContain('put it in Todo')
    await click('Done')
    expect(page()).toBeNull()
    expect((await openMore()).map((item) => item.label)).not.toContain('Get started')
  })

  it('gives a line to start the first one to whom starts it from the chat', async () => {
    const share = shares('sends')
    board([...ADDED, 'rule_no', 'rule_heard'])
    await mount()
    expect(heading()).toBe('Get the first one done')
    await click('Share')
    expect(share).toHaveBeenCalledWith({ text: 'Work on BIKE-2 in Zirkular' })
  })

  it('takes the name of a project and the issues from somebody who writes them', async () => {
    const created = vi.spyOn(api, 'createProject').mockResolvedValue({ project: { id: 'p1' }, events: [] } as never)
    shares('sends')
    await mount()
    await click('Set it up yourself')
    expect(heading()).toBe('What are you working on?')
    await type('Ortega Bikes')
    await enter()
    expect(created).toHaveBeenCalledWith({ name: 'Ortega Bikes', key: 'OB' })
    await sees([...NEW, 'bike_first'])
    expect(heading()).toBe('Send this to your agent')
    await click('Share')

    await sees([...NEW, 'bike_first', 'lark', 'setup'])
    expect(heading()).toBe('What needs doing?')
    expect(button('Give them to Lark')!.disabled).toBe(true)
    const issue = vi.spyOn(api, 'createIssue').mockResolvedValue({ issue: { key: 'BIKE-2' }, events: [] } as never)
    await type('Fix the install steps')
    await enter()
    expect(issue.mock.calls[0]![0]).toMatchObject({ project_id: 'p1', title: 'Fix the install steps', status: 'backlog' })

    await sees([...NEW, 'bike_first', 'lark', 'setup', 'written'])
    expect(page()!.querySelectorAll('ul li').length).toBe(2)
    const give = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] } as never)
    await click('Give them to Lark')
    expect(give.mock.calls.length).toBe(2)
    await sees([...NEW, 'bike_first', 'lark', 'setup', 'given'])
    expect(heading()).toBe('Should Lark pick up issues on its own?')
  })

  it('gives a line to go on when the agent does not react', async () => {
    const share = shares('sends')
    board(SENT)
    await mount()
    await wait(TOO_LONG_MS)
    expect(text()).toContain('Lark has not reacted to your answer yet')
    await click('Share')
    expect(share).toHaveBeenCalledWith({ text: 'I answered in Zirkular. Go on.' })
  })

  it.each([
    ['the fork', NEW, undefined, WELCOME],
    ['the line', NEW, 'Let your agent do it', 'Send this to your agent'],
    ['the name', NEW, 'Set it up yourself', 'What are you working on?'],
    ['the first question', ASKED, undefined, 'Pick your first issues'],
    ['the second question', [...ADDED, 'rule'], undefined, 'Should Lark pick up issues on its own?'],
  ] as const)('is at %s again after a reload', async (_, names, press, title) => {
    board([...names])
    await mount()
    if (press) await click(press)
    await reload()
    expect(heading()).toBe(title)
  })

  it.each(list.cases)('is at the same step after a reload: $name', async (c) => {
    if (c.now) vi.setSystemTime(c.now)
    board(c.board)
    keep(c.way ? { way: c.way } : {})
    const steps = () => [heading(), ...[...page()!.querySelectorAll('.su-page-steps > li')].map((li) => li.className)]
    await mount()
    const before = steps()
    expect(before[0]).toBeTruthy()
    await reload()
    expect(steps()).toEqual(before)
  })
})

describe('the board of a phone', () => {
  it('opens on the column of the first issue, once', async () => {
    board(ASKED)
    await mount()
    await click('Open Inbox')
    const backlog = column('backlog')
    await sees(ADDED)
    await wait(100)
    expect(at).toBe(BOARD)
    expect(backlog).toHaveBeenCalledTimes(1)
    expect(backlog).toHaveBeenCalledWith({ inline: 'center', block: 'nearest' })
  })

  it('outlines the card that changed without moving the column they look at', async () => {
    board(ADDED)
    await mount(BOARD)
    await click('Close')
    const card = document.body.appendChild(document.createElement('div'))
    card.className = 'kcard'
    card.dataset.key = 'BIKE-2'
    card.scrollIntoView = vi.fn()
    card.animate = vi.fn()
    await sees([...YES, 'setup_done', 'two_todo'])
    await wait(100)
    expect(card.animate).toHaveBeenCalled()
    expect(card.scrollIntoView).not.toHaveBeenCalled()
    card.remove()
  })

  it('does not open while they read the page', async () => {
    board(ASKED)
    await mount()
    await sees(ADDED)
    expect(at).toBe('/home/decisions')
  })
})

describe('the end, which shows by itself', () => {
  const BEFORE_END = [...YES, 'setup_done', 'two_review', 'check']
  const A_MOMENT_MS = 1_000
  const ISSUE = '/home/issue/BIKE-2'
  const field = () => host.querySelector<HTMLInputElement>('#main input')!

  /** They closed the page before the last step was done, and are somewhere else in the app. */
  const away = async (path: string) => {
    board(BEFORE_END)
    await mount(path)
    if (page()) await click('Close')
  }
  const isOver = async () => (await openMore()).every((item) => item.label !== 'Get started')

  it.each([
    ['the board', BOARD],
    ['Pulse', '/home/pulse'],
    ['My issues', '/home/my'],
    ['the projects', '/home/projects'],
  ])('opens on %s', async (_, path) => {
    await away(path)
    expect(page()).toBeNull()
    await sees(DONE)
    expect(heading()).toBe('You are set up')
    expect(at).toBe(path)
  })

  it('opens over the board, when the same answer brings the board', async () => {
    await away('/home/decisions')
    await sees(DONE)
    expect(at).toBe(BOARD)
    expect(heading()).toBe('You are set up')
  })

  it('waits while they read an issue, and opens after', async () => {
    await away(ISSUE)
    await sees(DONE)
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    await go(BOARD)
    expect(heading()).toBe('You are set up')
  })

  it('does not open over an issue they have just tapped', async () => {
    await away(BOARD)
    // What the agent finishes is heard before the issue is drawn.
    await act(async () => {
      goTo(ISSUE)
      board(DONE)
    })
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
  })

  it('waits while a menu is open', async () => {
    await away(BOARD)
    await openMore()
    await sees(DONE)
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    await act(async () => closeMenu())
    await wait(A_MOMENT_MS)
    expect(heading()).toBe('You are set up')
  })

  it('waits while they write in a field', async () => {
    await away(BOARD)
    await act(async () => field().focus())
    await sees(DONE)
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    await act(async () => field().blur())
    await wait(A_MOMENT_MS)
    expect(heading()).toBe('You are set up')
  })

  it('waits on the page of the answered question until its Undo is gone', async () => {
    await away('/home/decisions/r2')
    // Their answer can still be undone.
    await sees(DONE, { before: [...ADDED, 'rule'] })
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    expect(at).toBe('/home/decisions/r2')
    await sees(DONE)
    expect(at).toBe(BOARD)
    expect(heading()).toBe('You are set up')
  })

  it('never covers an open question', async () => {
    await away('/home/decisions')
    await sees([...DONE, 'check'])
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    await sees([...DONE, 'check_sent'])
    await sees(DONE)
    await wait(A_MOMENT_MS)
    expect(heading()).toBe('You are set up')
  })

  it('does not open on the first look, and More still has its row', async () => {
    board(BEFORE_END, { caughtUp: false })
    keep({ shut: true })
    await mount(BOARD)
    await sees(DONE)
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    await reload(BOARD)
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    expect((await openMore())[0]).toMatchObject({ label: 'Get started', note: '4 of 4' })
  })

  it.each([
    ['Close', () => click('Close')],
    ['another tab', () => tab('Pulse')],
    [
      'another row of More',
      async () => {
        await openMore()
        await pick('Members')
      },
    ],
  ])('is the end of the steps when they leave it by %s', async (_, leave) => {
    await away(BOARD)
    await sees(DONE)
    await leave()
    expect(page()).toBeNull()
    expect(await isOver()).toBe(true)
  })

  it('does not come to a computer, nor to a phone after it', async () => {
    await resize(DESKTOP_WINDOW)
    board(BEFORE_END)
    keep({ folded: true })
    await mount(BOARD)
    await sees(DONE)
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
    await resize(PHONE_WINDOW)
    await wait(A_MOMENT_MS)
    expect(page()).toBeNull()
  })

  it('shows the Done column of the board when the end comes over it', async () => {
    await away(BOARD)
    const done = column('done')
    const backlog = column('backlog')
    await sees(DONE)
    await wait(100)
    expect(heading()).toBe('You are set up')
    expect(done).toHaveBeenCalledWith(CENTERED)
    expect(backlog).not.toHaveBeenCalled()
  })

  it('shows the Done column when the end comes while the page is already open on the board', async () => {
    board(BEFORE_END)
    await mount(BOARD)
    expect(page()).not.toBeNull()
    const done = column('done')
    await sees(DONE)
    await wait(100)
    expect(done).toHaveBeenCalledWith(CENTERED)
  })

  it.each([
    ['Done', () => click('Done')],
    ['Close', () => click('Close')],
  ])('shows the Done column when they close the end by %s', async (_, close) => {
    board(BEFORE_END)
    await mount(BOARD)
    const done = column('done')
    await sees(DONE)
    await wait(100)
    done.mockClear()
    await close()
    await wait(100)
    expect(done).toHaveBeenCalledWith(CENTERED)
  })

  it('shows the Done column of the board that the end opens from the Inbox', async () => {
    await away('/home/decisions')
    const done = column('done')
    const backlog = column('backlog')
    await sees(DONE)
    await wait(100)
    expect(at).toBe(BOARD)
    expect(done).toHaveBeenCalledWith(CENTERED)
    expect(backlog).not.toHaveBeenCalled()
  })

  it('does not scroll the board of a page that is not the board', async () => {
    await away('/home/pulse')
    const done = column('done')
    await sees(DONE)
    await wait(100)
    expect(heading()).toBe('You are set up')
    expect(at).toBe('/home/pulse')
    expect(done).not.toHaveBeenCalled()
  })

  it('does not scroll the board of a computer', async () => {
    await resize(DESKTOP_WINDOW)
    board(BEFORE_END)
    keep({ folded: true })
    await mount(BOARD)
    const done = column('done')
    await sees(DONE)
    await wait(100)
    expect(done).not.toHaveBeenCalled()
  })

  it('does not scroll the board again on a later visit', async () => {
    await away(BOARD)
    const done = column('done')
    await sees(DONE)
    await click('Done')
    await wait(100)
    done.mockClear()
    await go('/home/pulse')
    await go(BOARD)
    await wait(100)
    expect(done).not.toHaveBeenCalled()
  })
})
