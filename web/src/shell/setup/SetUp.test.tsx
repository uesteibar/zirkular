// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member, type Workspace } from '../../api'
import { receiveEvents, useReplica } from '../../replica/store'
import { type LogEvent } from '../../replica/types'
import { useSession } from '../../session'
import { useMenu, type MenuConfig } from '../../ui/menu'
import { useToast } from '../../ui/toast'
import { useUi } from '../../ui/state'
import { GetStarted } from '../GetStarted'
import { useGlobalKeys } from '../keys'
import { NavigatorBridge, goTo } from '../navigator'
import { setCurrentWorkspace } from '../workspace'
import { openSwitcher } from '../WorkspaceSwitcher'
import { useWorkspaces } from '../workspaces'
import { boardOf } from './parity'
import { forgetCodes, keptAt, keptKey } from './device'
import { SetUpHost } from './SetUp'

vi.mock('../../ui/state', async (original) => ({ ...(await original<object>()), reducedMotion: () => true }))

const T0 = 75_000
const CODE_MS = 600_000
/** An agent has 60 seconds to react. */
const TOO_LONG_MS = 61_000

const NEW = ['personal']
const IN = [...NEW, 'lark', 'bike', 'setup']
const ASKED = [...IN, 'picks']
const SENT = [...IN, 'picks_sent']
const ADDED = [...SENT, 'picks_heard', 'backlog']
const YES = [...ADDED, 'rule_yes', 'rule_heard']
const DONE = [...YES, 'setup_done', 'two_done', 'claimed_by_itself']

let workspaces = 0
let root: Root
let host: HTMLElement
let at = ''
let copied: string[] = []

const useHome = (role: Workspace['role'] = 'owner') => {
  const home: Workspace = { id: `s${++workspaces}`, slug: 'home', name: 'Home', role, owners: [] }
  useWorkspaces.setState({ list: [home], open: home.id })
  setCurrentWorkspace('home')
}

/** What the server says is on the board. `held`: an answer that is on the screen and not out yet, by the board without it. */
const board = (names: string[], { before, caughtUp = true }: { before?: string[]; caughtUp?: boolean } = {}) => {
  const view = boardOf(names)
  useReplica.setState({ base: before ? boardOf(before) : view, view, overlays: [], held: [], phase: 'ready', live: true, caughtUp, fresh: false })
}
const sees = (...args: Parameters<typeof board>) => act(async () => board(...args))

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
        <button className="ws-btn">Home</button>
        <GetStarted />
      </MemoryRouter>,
    )
  })
const unmount = () =>
  act(async () => {
    root.unmount()
    host.remove()
  })
const remount = async (path?: string) => {
  await unmount()
  await mount(path)
}
const go = (to: string) => act(async () => goTo(to))
const wait = (ms: number) => act(async () => void (await vi.advanceTimersByTimeAsync(ms)))

const panel = () => host.querySelector('.su-panel')
const card = () => host.querySelector('.gs-card')
const title = () => panel()?.querySelector('h2')?.textContent
const now = () => card()?.querySelector('.gs-step.next, .gs-step.busy')?.textContent
const button = (name: string) => [...document.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent)?.trim().startsWith(name))!
const click = (name: string) => act(async () => button(name).click())
const type = (text: string) =>
  act(async () => {
    const input = panel()!.querySelector('input')!
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, text)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
const enter = () => act(async () => panel()!.querySelector('form')!.requestSubmit())
const rowsOf = (menu: MenuConfig) => menu.itemsNow?.('') ?? menu.items
const menuRows = () => {
  const { menu } = useMenu.getState()
  return menu ? rowsOf(menu).map((i) => i.label) : []
}
const pick = (label: string) =>
  act(async () => {
    const menu = useMenu.getState().menu!
    menu.onPick(rowsOf(menu).find((i) => i.label === label)!.id)
  })

let codes = 0
beforeEach(async () => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  vi.useFakeTimers({ now: T0 })
  codes = 0
  copied = []
  Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText: async (t: string) => void copied.push(t) } })
  vi.spyOn(api, 'createConnectCode').mockImplementation(async () => ({ code: `CODE-${++codes}`, expires_at: Date.now() + CODE_MS }))
  vi.spyOn(api, 'issue').mockRejectedValue(new Error('no server here'))
  // jsdom has no layout, and the focus goes only to what is drawn.
  vi.spyOn(Element.prototype, 'getClientRects').mockReturnValue([{}] as unknown as DOMRectList)
  useSession.setState({ member: { id: 'u1', name: 'Nora Vidal', short: 'Nora' } as Member })
  useMenu.setState({ menu: null, lastClosed: null })
  useHome()
  board(NEW)
})
afterEach(async () => {
  await unmount()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('who gets the panel', () => {
  it('is the owner of an empty workspace, with the app behind it as a picture', async () => {
    await mount()
    expect(title()).toBe('Welcome, Nora. Who sets up your workspace?')
    expect(document.activeElement).toBe(panel()!.querySelector('h2'))
    expect(card()).toBeNull()
  })

  it.each([
    ['an invited person', 'member', NEW],
    ['an owner with a shared project', 'owner', [...NEW, 'bike_first']],
  ] as const)('%s keeps the three rows of today', async (_, role, names) => {
    useHome(role)
    board([...names])
    await mount()
    expect(panel()).toBeNull()
    expect([...card()!.querySelectorAll('.gs-step')].map((r) => r.textContent)).toContain('Connect an agent')
  })

  it('waits for the server, because an old copy may look empty', async () => {
    board(NEW, { caughtUp: false })
    await mount()
    expect(panel()).toBeNull()
    await sees(NEW)
    expect(panel()).not.toBeNull()
  })

  it('stays when the connection goes', async () => {
    await mount()
    await sees(NEW, { caughtUp: false })
    await remount()
    expect(panel()).not.toBeNull()
  })
})

describe('the line for the agent', () => {
  it('names the page of the chosen way', async () => {
    await mount()
    await click('Let your agent do it')
    await click('Copy')
    expect(copied).toEqual([`Set me up on Zirkular: read ${location.origin}/start/CODE-1 and do what it says.`])
    expect(panel()!.textContent).toContain('Waiting for your agent')
    await wait(TOO_LONG_MS)
    expect(panel()!.textContent).toContain('Look at its chat')
  })

  it('goes back to the two ways', async () => {
    await mount()
    await click('Let your agent do it')
    await click('Back')
    expect(title()).toContain('Who sets up your workspace?')
  })

  it('is the same after a reload, while its code works', async () => {
    await mount()
    await click('Let your agent do it')
    await click('Copy')
    await remount()
    expect(panel()!.textContent).toContain('/start/CODE-1 ')
    expect(button('Copied')).toBeTruthy()
  })

  it('is a new one when the code runs out, to copy again', async () => {
    await mount()
    await click('Let your agent do it')
    await click('Copy')
    await wait(CODE_MS + 1_000)
    expect(panel()!.textContent).toContain('/start/CODE-2 ')
    expect(panel()!.textContent).toContain('stopped working')
    await click('Copy')
    expect(copied[1]).toContain('/start/CODE-2 ')
    expect(panel()!.textContent).not.toContain('stopped working')
  })

  it('says when it cannot be made, and tries again', async () => {
    vi.mocked(api.createConnectCode).mockRejectedValueOnce(new Error('offline'))
    await mount()
    await click('Let your agent do it')
    expect(panel()!.querySelector('[role=alert]')!.textContent).toContain('could not make your line')
    await click('Try again')
    expect(panel()!.textContent).toContain('/start/CODE-1 ')
  })

  it('leaves the device once the agent is in', async () => {
    await mount()
    await click('Let your agent do it')
    expect(keptAt(keptKey())!.code).toBe('CODE-1')
    await sees([...NEW, 'lark'])
    expect(keptAt(keptKey())!.code).toBeUndefined()
    expect(title()).toBe('Your agent is here')
  })
})

describe('the first answer', () => {
  const start = async (names: string[], path?: string) => {
    await mount(path)
    await click('Let your agent do it')
    await sees(names)
  }

  it('is asked for in the Inbox', async () => {
    await start(ASKED, '/home/projects')
    expect(title()).toBe('Lark has a question for you')
    await click('Open Inbox')
    expect(at).toBe('/home/decisions')
    expect(title()).toBe('This is your Inbox')
  })

  it('folds the panel and opens the board in one move, once it cannot be taken back', async () => {
    await start(ASKED)
    await sees(SENT, { before: ASKED })
    expect(title()).toBe('Your answer is sent')
    expect(at).toBe('/home/decisions')
    await sees(SENT)
    expect(panel()).toBeNull()
    expect(now()).toBe('Add your first issues')
    expect(at).toBe('/home/project/p1')
    expect(card()!.contains(document.activeElement)).toBe(true)
  })

  it('moves nothing when it is taken back', async () => {
    await start(ASKED)
    await sees(SENT, { before: ASKED })
    await sees(ASKED)
    expect(title()).toBe('This is your Inbox')
    expect(at).toBe('/home/decisions')
  })

  it('waits for the receipt to go, and does not take a page the person opened', async () => {
    await start(ASKED)
    await go('/home/decisions/r1')
    await sees(SENT)
    expect(at).toBe('/home/decisions/r1')
    await go('/home/decisions')
    expect(at).toBe('/home/project/p1')
  })

  it('leaves the person on the page they went to', async () => {
    await start(ASKED)
    await go('/home/issue/BIKE-1')
    await sees(SENT)
    expect(panel()).toBeNull()
    expect(at).toBe('/home/issue/BIKE-1')
    await go('/home/decisions')
    expect(at).toBe('/home/decisions')
  })

  it('in own words keeps the panel until the agent read them, and the board comes with the first issue', async () => {
    await start(ASKED)
    await sees([...IN, 'picks_words'])
    expect(title()).toBe('Your answer is sent')
    await sees([...IN, 'picks_words', 'picks_heard'])
    expect(panel()).toBeNull()
    expect(at).toBe('/home/decisions')
    await sees([...IN, 'picks_words', 'picks_heard', 'backlog'])
    expect(at).toBe('/home/project/p1')
  })
})

describe('the later answers', () => {
  const inCard = async (names: string[], path?: string) => {
    board(NEW)
    await mount(path)
    await click('Let your agent do it')
    await sees(names)
  }

  it('do not move an Inbox that has another question', async () => {
    await inCard([...ADDED, 'rule'])
    await sees([...ADDED, 'rule_yes', 'wren', 'wren_asks'])
    expect(at).toBe('/home/decisions')
  })

  it('give a line for the chat when nothing happens on the board', async () => {
    await inCard([...ADDED, 'rule'])
    await sees([...ADDED, 'rule_yes'])
    expect(card()!.textContent).toContain('Your answer is sent.')
    await wait(TOO_LONG_MS)
    expect(card()!.textContent).toContain('Lark has not reacted to your answer yet.')
    await click('Copy')
    expect(copied).toEqual(['I answered in Zirkular. Go on.'])
  })

  it.each([
    ['the question', [...ADDED, 'rule'], 'Should Lark', '/home/decisions/r2'],
    ['the issue it works on', [...YES, 'setup_done', 'two_auto'], 'Get the first one done', '/home/issue/BIKE-2'],
    ['the board', [...YES, 'setup_done', 'two_todo'], 'Get the first one done', '/home/project/p1'],
  ])('a row opens %s', async (_, names, row, to) => {
    await inCard(names, '/home/projects')
    await click(row)
    expect(at).toBe(to)
  })
})

describe('an agent that stops', () => {
  /** 3 minutes, whatever the agent did last in these boards. */
  const QUIET_MS = 190_000
  const goOn = (page: string) => `Go on with my Zirkular set-up: read ${location.origin}/start/${page} and do what is left. You have joined already.`

  it('is told in the panel, with a line for its chat, until it does something', async () => {
    await mount()
    await click('Let your agent do it')
    await sees([...NEW, 'lark'])
    expect(title()).toBe('Your agent is here')
    await wait(QUIET_MS)
    expect(title()).toBe('Nothing new from Lark for 3 minutes')
    expect(panel()!.querySelector('.su-doing .pulse')).toBeNull()
    await click('Copy')
    expect(copied).toEqual([goOn('again')])
    await remount()
    expect(title()).toBe('Nothing new from Lark for 3 minutes')
    const project: LogEvent = { seq: 910, at: Date.now(), actor: 'a1', kind: 'comment.created', issue_key: 'BIKE-1', payload: {} }
    await sees(IN)
    await act(async () => receiveEvents([project]))
    expect(title()).toBe('Lark proposes the first issues')
  })

  it('is told in the card, by the way they chose', async () => {
    await mount()
    await click('Set it up yourself')
    await sees([...NEW, 'bike_first', 'lark', 'setup', 'given'])
    expect(card()!.textContent).toContain('Lark checks if its computer can do this.')
    await wait(QUIET_MS)
    expect(card()!.textContent).toContain('Nothing new from Lark for 3 minutes.')
    await click('Copy')
    expect(copied).toEqual([goOn('again/self')])
  })

  it('gives a line to start the first one when its computer sleeps', async () => {
    board([...YES, 'setup_done', 'two_todo'])
    await mount()
    expect(card()!.textContent).toContain('Lark starts BIKE-2 within 2 minutes.')
    await wait(320_000)
    expect(card()!.textContent).toContain('Lark has not started BIKE-2 yet.')
    await click('Copy')
    expect(copied).toEqual(['Work on BIKE-2 in Zirkular'])
  })
})

describe('the card that changed', () => {
  const BOARD = '/home/project/p1'
  let shown: string[] = []
  const draw = (...keys: string[]) =>
    keys.forEach((key) => {
      const el = document.body.appendChild(document.createElement('div'))
      el.className = 'kcard'
      el.dataset.key = key
      el.scrollIntoView = () => {}
      el.animate = () => (shown.push(key), {} as Animation)
    })
  beforeEach(() => {
    shown = []
    draw('BIKE-1', 'BIKE-2', 'BIKE-3')
  })
  afterEach(() => document.querySelectorAll('.kcard').forEach((el) => el.remove()))
  const settle = () => wait(2_000)

  it('is the first of the picked issues when they arrive, and the first issue each time it changes column', async () => {
    board([...SENT, 'picks_heard'])
    await mount(BOARD)
    await sees(ADDED)
    await settle()
    expect(shown).toEqual(['BIKE-2'])
    await sees(YES)
    await sees([...YES, 'setup_done', 'two_todo'])
    await settle()
    expect(shown).toEqual(['BIKE-2', 'BIKE-2'])
    await sees([...YES, 'setup_done', 'two_auto'])
    await sees([...YES, 'setup_done', 'two_auto', 'rule_unheard'])
    await settle()
    expect(shown).toHaveLength(3)
  })

  it('is shown on the board that opens because of it', async () => {
    board([...IN, 'picks_words', 'picks_heard'])
    await mount()
    await sees([...IN, 'picks_words', 'picks_heard', 'backlog'])
    await settle()
    expect(at).toBe(BOARD)
    expect(shown).toEqual(['BIKE-2'])
  })

  it.each([
    ['on the first look, while the board still comes in', BOARD, false],
    ['on another page', '/home/members', true],
  ])('is not shown %s', async (_, path, caughtUp) => {
    board([...SENT, 'picks_heard'], { caughtUp })
    await mount(path)
    await sees(ADDED)
    await settle()
    expect(shown).toEqual([])
  })

  it('is not shown once they hid the steps', async () => {
    board([...SENT, 'picks_heard'])
    await mount(BOARD)
    await click('Hide')
    await sees(ADDED)
    await settle()
    expect(shown).toEqual([])
  })
})

describe('the person who sets it up', () => {
  it('names a project, writes issues and gives them to the agent', async () => {
    const created = vi.spyOn(api, 'createProject').mockResolvedValue({ project: { id: 'p1' }, events: [] } as never)
    await mount()
    await click('Set it up yourself')
    expect(document.activeElement).toBe(panel()!.querySelector('input'))
    await type('Ñandú & Co')
    await enter()
    expect(created).toHaveBeenCalledWith({ name: 'Ñandú & Co', key: 'NC' })
    expect(at).toBe('/home/project/p1')
    await sees([...NEW, 'bike_first'])
    await click('Copy')
    expect(copied[0]).toContain('/start/CODE-1/self and do')

    await sees([...NEW, 'bike_first', 'lark', 'setup'])
    expect(title()).toBe('What needs doing?')
    expect(button('Give them to Lark').disabled).toBe(true)
    const issue = vi.spyOn(api, 'createIssue').mockResolvedValue({ issue: { key: 'BIKE-2' }, events: [] } as never)
    await type('Fix the install steps')
    await enter()
    expect(issue.mock.calls[0]![0]).toMatchObject({ project_id: 'p1', title: 'Fix the install steps', status: 'backlog' })
    expect(panel()!.querySelector('input')!.value).toBe('')

    await sees([...NEW, 'bike_first', 'lark', 'setup', 'written'])
    const give = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] } as never)
    await click('Give them to Lark')
    expect(give.mock.calls.map(([key, patch]) => [key, patch])).toEqual([
      ['BIKE-2', { assignee_id: 'a1' }],
      ['BIKE-3', { assignee_id: 'a1' }],
    ])
    expect(useToast.getState().toasts).toEqual([])
    await sees([...NEW, 'bike_first', 'lark', 'setup', 'given'])
    expect(panel()).toBeNull()
    expect(now()).toBe('Should Lark pick up issues on its own?')
  })

  it('hears that a name was not taken', async () => {
    vi.spyOn(api, 'createProject').mockRejectedValue(new Error('no'))
    await mount()
    await click('Set it up yourself')
    await type('Bikes')
    await enter()
    expect(panel()!.querySelector('[role=alert]')!.textContent).toContain('did not take this name')
  })

  it('gets the words of an issue back when it was not made', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(new Error('offline'))
    await mount()
    await click('Set it up yourself')
    await sees([...NEW, 'bike_first', 'lark', 'setup'])
    await type('Fix the install steps')
    await enter()
    expect(panel()!.querySelector('input')!.value).toBe('Fix the install steps')
  })
})

describe('the card', () => {
  it('has the skipped panel in it, and opens it again', async () => {
    await mount()
    await click('Skip the setup')
    expect(panel()).toBeNull()
    expect(now()).toBe('Connect your agent')
    await click('Connect your agent')
    expect(title()).toContain('Who sets up your workspace?')
  })

  it('shows the right step on a computer that never saw it, and moves nothing', async () => {
    board(YES)
    await mount()
    expect(panel()).toBeNull()
    expect(now()).toBe('Should Lark pick up issues on its own?')
    expect(at).toBe('/home/decisions')
  })

  it('goes when hidden, and comes back from the workspace menu', async () => {
    board(YES)
    await mount()
    await click('Hide')
    expect(card()).toBeNull()
    expect(document.activeElement).toBe(button('Home'))
    await remount()
    expect(card()).toBeNull()
    await act(async () => openSwitcher(button('Home')))
    await pick('Get started')
    expect(card()).not.toBeNull()
  })

  it('has no way back once the four steps are done', async () => {
    board(YES)
    await mount()
    await click('Hide')
    await sees(DONE)
    await act(async () => openSwitcher(button('Home')))
    expect(menuRows()).not.toContain('Get started')
  })

  it('ends with four ticks, then the last words, and is gone for good', async () => {
    board(YES)
    await mount()
    await sees(DONE)
    expect(card()!.textContent).toContain('You are set up')
    expect(card()!.querySelectorAll('.gs-step.done')).toHaveLength(4)
    await wait(3_000)
    expect(card()!.querySelectorAll('.gs-step')).toHaveLength(0)
    await click('Done')
    expect(card()).toBeNull()
    await sees([...DONE, 'two_canceled'])
    expect(card()).toBeNull()
  })

  it('has its rows in the menu of the folded sidebar', async () => {
    board([...ADDED, 'rule_no', 'rule_heard'])
    await mount()
    await act(async () => host.querySelector<HTMLElement>('.gs-rail')!.click())
    expect(menuRows()).toEqual(['Connect your agent', 'Add your first issues', 'You tell Lark when to start', 'Get the first one done', 'Hide these steps'])
    await pick('Get the first one done')
    expect(copied).toEqual(['Work on BIKE-2 in Zirkular'])
  })
})

function Keys() {
  useGlobalKeys()
  return null
}

describe('the app behind the panel', () => {
  const press = (key: string) => act(async () => void document.body.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true })))
  const withApp = async (inert: boolean) => {
    const app = document.body.appendChild(document.createElement('div'))
    app.className = 'app'
    app.toggleAttribute('inert', inert)
    const keys = createRoot(document.body.appendChild(document.createElement('div')))
    await act(async () => keys.render(<MemoryRouter><Keys /></MemoryRouter>))
    await press('c')
    await act(async () => keys.unmount())
    app.remove()
  }

  it.each([
    ['answers no key while it is a picture', true],
    ['answers its keys again beside the panel', false],
  ])('%s', async (_, picture) => {
    await mount()
    useUi.setState({ newIssue: null })
    await withApp(picture)
    expect(useUi.getState().newIssue === null).toBe(picture)
    useUi.setState({ newIssue: null })
  })
})

it('a sign-out takes the code off the device, and keeps where they are', async () => {
  await mount()
  await click('Set it up yourself')
  await sees([...NEW, 'bike_first'])
  const key = keptKey()
  expect(localStorage.getItem(key!)).toContain('CODE-1')
  forgetCodes()
  expect(localStorage.getItem(key!)).not.toContain('CODE-1')
  expect(keptAt(key)!.way).toBe('self')
})

it('a claim that comes with the stream says how the agent started', async () => {
  board([...ADDED, 'rule_words', 'rule_heard'])
  useUi.setState({ palette: false })
  await mount()
  const claim: LogEvent = { seq: 900, at: 94_000, actor: 'a1', kind: 'issue.claimed', issue_key: 'BIKE-2', payload: { member: 'a1', label: 'zk-auto' } }
  const start: LogEvent = { seq: 901, at: 94_001, actor: 'a1', kind: 'issue.updated', issue_key: 'BIKE-2', payload: { status: { from: 'backlog', to: 'in_progress' } } }
  await act(async () => receiveEvents([claim, start]))
  expect(card()!.textContent).toContain('Lark picks up issues itself')
  expect(now()).toBe('Get the first one done')
})
