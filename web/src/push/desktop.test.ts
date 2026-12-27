import { readFileSync } from 'node:fs'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { setNavigator } from '../shell/navigator'
import {
  endDesktopNotifications,
  inDesktopApp,
  OPEN_EVENT,
  readDesktopNotifications,
  startDesktopNotifications,
  switchDesktopNotifications,
} from './desktop'

const STREAM = '/api/me/notifications/stream'

class Source {
  static all: Source[] = []
  static get last() {
    return Source.all[Source.all.length - 1]
  }
  closed = false
  onopen?: () => void
  onmessage?: (m: { data: string; lastEventId: string }) => void
  onerror?: () => void
  constructor(readonly url: string) {
    Source.all.push(this)
  }
  close() {
    this.closed = true
  }
  message(id: string, body: object) {
    this.onmessage?.({ data: JSON.stringify({ v: 1, ...body }), lastEventId: id })
  }
}

type Calls = [string, unknown][]

/** A window inside an app that answers `commands`, and refuses the others as Tauri does. */
function inApp(commands: Record<string, (args: unknown) => unknown> = {}) {
  const calls: Calls = []
  const offered: Record<string, (args: unknown) => unknown> = {
    notifications_state: () => ({ state: 'on' }),
    show_notification: () => null,
    clear_notification: () => null,
    notifications_up: () => null,
    ...commands,
  }
  const invoke = async (command: string, args?: unknown) => {
    if (!offered[command]) throw `${command} not allowed. Command not found`
    calls.push([command, args])
    return offered[command](args)
  }
  const window = Object.assign(new EventTarget(), { __TAURI_INTERNALS__: { invoke } })
  vi.stubGlobal('window', window)
  return { window, calls, handed: () => calls.filter(([command]) => command !== 'notifications_state') }
}

const oldApp = () => {
  const window = Object.assign(new EventTarget(), {
    __TAURI_INTERNALS__: { invoke: (command: string) => Promise.reject(`${command} not allowed. Command not found`) },
  })
  vi.stubGlobal('window', window)
  return window
}

/** What `/api/me` answers when a dropped stream asks whether the session is still good. */
let session: () => Response
const settle = () => vi.advanceTimersByTimeAsync(0)
let stop: (() => void) | undefined

beforeEach(() => {
  vi.useFakeTimers()
  Source.all = []
  const stored = new Map<string, string>()
  vi.stubGlobal('sessionStorage', {
    getItem: (key: string) => stored.get(key) ?? null,
    setItem: (key: string, value: string) => void stored.set(key, value),
    removeItem: (key: string) => void stored.delete(key),
  })
  vi.stubGlobal('EventSource', Source)
  session = () => new Response('{}', { status: 200 })
  vi.stubGlobal('fetch', async () => session())
})
afterEach(async () => {
  stop?.()
  stop = undefined
  await settle()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

async function start() {
  stop = startDesktopNotifications()
  await settle()
}

describe('what the app offers', () => {
  it('is nothing in a browser', async () => {
    vi.stubGlobal('window', new EventTarget())
    expect(inDesktopApp()).toBe(false)
    expect(await readDesktopNotifications()).toBeNull()
    await start()
    expect(Source.all).toEqual([])
    endDesktopNotifications()
    await settle()
  })

  it('is nothing in an app from before notifications, without an error', async () => {
    oldApp()
    expect(await readDesktopNotifications()).toBeNull()
    await start()
    expect(Source.all).toEqual([])
    endDesktopNotifications()
    await settle()
  })

  it('is its state here, and the switch', async () => {
    const app = inApp({ set_notifications: () => ({ state: 'off' }) })
    expect(await readDesktopNotifications()).toEqual({ state: 'on' })
    expect(await switchDesktopNotifications(false)).toEqual({ state: 'off' })
    expect(app.calls).toContainEqual(['set_notifications', { on: false }])
  })
})

describe('following the stream', () => {
  const show = { type: 'show', workspace: 'acme', issue: 'ZIR-1', title: 'Pay', count: 1, alert: true }

  it('hands each message to the app', async () => {
    const app = inApp()
    await start()
    expect(Source.last.url).toBe(STREAM)
    Source.last.message('10', { type: 'up', issues: [{ workspace: 'acme', issue: 'ZIR-2' }] })
    Source.last.message('11', show)
    Source.last.message('12', { type: 'clear', workspace: 'home', issue: 'ZIR-1' })
    Source.last.message('13', { type: 'something-newer' })
    await settle()
    expect(app.handed()).toEqual([
      ['notifications_up', { issues: [{ workspace: 'acme', issue: 'ZIR-2' }] }],
      ['show_notification', { message: { v: 1, ...show } }],
      ['clear_notification', { workspace: 'home', issue: 'ZIR-1' }],
    ])
  })

  it('does not let a clear overtake the show before it', async () => {
    let shown = () => {}
    const app = inApp({ show_notification: () => new Promise<void>((done) => (shown = done)) })
    await start()
    Source.last.message('11', show)
    Source.last.message('12', { type: 'clear', workspace: 'acme', issue: 'ZIR-1' })
    await settle()
    expect(app.handed().map(([command]) => command)).toEqual(['show_notification'])
    shown()
    await settle()
    expect(app.handed().map(([command]) => command)).toEqual(['show_notification', 'clear_notification'])
  })

  it('after a break, opens a new source after the last id, waiting longer each time', async () => {
    inApp()
    await start()
    Source.last.message('41', show)
    const first = Source.last
    first.onerror!()
    expect(first.closed).toBe(true)
    await vi.advanceTimersByTimeAsync(999)
    expect(Source.all).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(Source.last.url).toBe(`${STREAM}?after=41`)
    Source.last.onerror!()
    await vi.advanceTimersByTimeAsync(1999)
    expect(Source.all).toHaveLength(2)
    await vi.advanceTimersByTimeAsync(1)
    expect(Source.all).toHaveLength(3)
    Source.last.onopen!()
    Source.last.onerror!()
    await vi.advanceTimersByTimeAsync(1000)
    expect(Source.all).toHaveLength(4)
  })

  it('keeps the last id over a page reload', async () => {
    inApp()
    await start()
    Source.last.message('41', show)
    await settle()
    stop!()
    await start()
    expect(Source.last.url).toBe(`${STREAM}?after=41`)
  })

  it('asks again for a message the app did not have yet when the page reloaded', async () => {
    let shown = () => {}
    inApp({ show_notification: () => new Promise<void>((done) => (shown = done)) })
    await start()
    Source.last.message('41', show)
    await settle()
    stop!()
    await start()
    expect(Source.last.url).toBe(STREAM)
    shown()
    await settle()
  })

  it('replays nothing after a sign-out, even with a message still on its way to the app', async () => {
    let shown = () => {}
    inApp({ show_notification: () => new Promise<void>((done) => (shown = done)) })
    await start()
    Source.last.message('41', show)
    await settle()
    endDesktopNotifications()
    stop!()
    shown()
    await settle()
    await start()
    expect(Source.last.url).toBe(STREAM)
  })

  it('keeps trying while the server is away', async () => {
    inApp()
    await start()
    session = () => new Response('', { status: 502 })
    Source.last.onerror!()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(Source.all.length).toBeGreaterThan(1)
  })

  it('stops once the session is gone', async () => {
    inApp()
    await start()
    session = () => new Response('{}', { status: 401 })
    Source.last.onerror!()
    await vi.advanceTimersByTimeAsync(600_000)
    expect(Source.all).toHaveLength(1)
  })

  it('closes the source when stopped', async () => {
    inApp()
    await start()
    stop!()
    expect(Source.last.closed).toBe(true)
  })

  it('takes all down on sign-out and replays nothing to who signs in next', async () => {
    const app = inApp()
    await start()
    Source.last.message('41', show)
    await settle()
    stop!()
    endDesktopNotifications()
    await settle()
    expect(app.handed().at(-1)).toEqual(['notifications_up', { issues: [] }])
    await start()
    expect(Source.last.url).toBe(STREAM)
  })
})

type DueCase = { name: string; zone: string; due_at: string; now: string; key: string; count: number; body: string }
/** The table that also holds the browser's words and the phone's. */
const DUE = JSON.parse(readFileSync(new URL('../../../android/parity/reminder-words.json', import.meta.url), 'utf8')) as { cases: DueCase[] }

describe('a reminder', () => {
  const home = process.env.TZ
  afterEach(() => {
    if (home === undefined) delete process.env.TZ
    else process.env.TZ = home
  })

  /** As the server sends it: `text` is in the issue's zone, for who does not know the kind. */
  const reminder = (c: DueCase) => ({
    type: 'show',
    workspace: 'acme',
    issue: c.key,
    title: 'Water the plants',
    count: c.count,
    alert: true,
    newest: { kind: 'due', actor: '', actor_id: '', text: 'Due now · 04:44', due_at: Date.parse(c.due_at) },
    open: { issue: c.key },
  })

  async function handedFor(c: DueCase) {
    process.env.TZ = c.zone
    vi.setSystemTime(new Date(c.now))
    const app = inApp()
    await start()
    Source.last.message('11', reminder(c))
    await settle()
    expect(app.handed()).toHaveLength(1)
    return app.handed()[0]![1] as { message: ReturnType<typeof reminder>; picture?: string }
  }

  // An installed app puts the key before the title and shows `text` as it gets it, so these words are all it needs.
  it.each(DUE.cases)('is handed with the time by this device: $name', async (c) => {
    const { message } = await handedFor(c)
    expect(message).toEqual({ v: 1, ...reminder(c), newest: { ...reminder(c).newest, text: c.body.split(` · ${c.key}`)[0] } })
  })

  it('goes with the clock as its picture', async () => {
    vi.stubGlobal('fetch', async (path: string) => new Response(path === '/icons/clock-mark.png' ? 'PNG' : 'no', { status: 200 }))
    expect((await handedFor(DUE.cases[0]!)).picture).toBe(`data:image/png;base64,${btoa('PNG')}`)
  })
})

describe('a click on a notification', () => {
  const click = (window: EventTarget) => {
    const event = new CustomEvent(OPEN_EVENT, { cancelable: true, detail: '/acme/decisions/r_0123456789ab' })
    window.dispatchEvent(event)
    return event.defaultPrevented
  }

  it('opens the page without a reload, and tells the app it did', async () => {
    const app = inApp()
    const went: string[] = []
    setNavigator((to) => went.push(to))
    await start()
    expect(click(app.window)).toBe(true)
    expect(went).toEqual(['/acme/decisions/r_0123456789ab'])
  })

  it('is left to the app once signed out, which then loads the address', async () => {
    const app = inApp()
    await start()
    stop!()
    expect(click(app.window)).toBe(false)
  })
})
