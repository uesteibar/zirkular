import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { describe, expect, it, vi } from 'vitest'
import { pathIn } from '../shell/routes'

const SOURCE = readFileSync(new URL('../../public/sw.js', import.meta.url), 'utf8')
const ORIGIN = 'https://zk.test'
const HOME = 'home'
const path = pathIn(HOME)

type Shown = { title: string; options: Record<string, any> }
type Fake = { tag?: string; close: () => void }

/** Runs sw.js against a fake worker scope: notifications replace by tag as the browser's do. */
function loadWorker(windows: any[] = [], databases?: object) {
  const handlers: Record<string, (e: any) => void> = {}
  const up = new Map<string, Shown>()
  const shownLog: Shown[] = []
  const opened: string[] = []
  const scope = {
    location: new URL(ORIGIN + '/sw.js'),
    addEventListener: (type: string, fn: (e: any) => void) => void (handlers[type] = fn),
    skipWaiting: () => Promise.resolve(),
    registration: {
      showNotification: async (title: string, options: Record<string, any>) => {
        // The browser refuses a silent notification that also renotifies.
        if (options.silent && options.renotify) throw new TypeError('silent and renotify')
        const shown = { title, options }
        shownLog.push(shown)
        up.set(options.tag, shown)
      },
      getNotifications: async ({ tag }: { tag?: string } = {}) =>
        [...up.entries()]
          .filter(([t]) => !tag || t === tag)
          .map(([t]): Fake => ({ tag: t, close: () => void up.delete(t) })),
    },
    clients: {
      claim: () => Promise.resolve(),
      matchAll: async () => windows,
      openWindow: async (url: string) => void opened.push(url),
    },
  }
  runInNewContext(SOURCE, { self: scope, URL, Response, caches: {}, fetch: vi.fn(), setTimeout: (fn: () => void, ms: number) => setTimeout(fn, ms), clearTimeout: (t: number) => clearTimeout(t), ...databases })
  const run = async (type: string, event: Record<string, any>) => {
    const waits: Promise<unknown>[] = []
    handlers[type]!({ ...event, waitUntil: (p: Promise<unknown>) => void waits.push(p) })
    await Promise.all(waits)
  }
  const push = (payload: unknown) => run('push', { data: { json: () => payload } })
  return { handlers, up, shownLog, opened, run, push }
}

const show = (over: Record<string, unknown> = {}) => ({
  v: 1,
  type: 'show',
  issue: 'ZIR-12',
  workspace: HOME,
  title: 'Ship push',
  count: 1,
  alert: true,
  newest: { kind: 'mention', actor: 'Bo', text: 'Look, @Ada' },
  open: { issue: 'ZIR-12' },
  ...over,
})

describe('the push handler', () => {
  it('shows "<issue> <title>" tagged with the workspace and the issue, with "<actor>: <text>" and a sound', async () => {
    const w = loadWorker()
    await w.push(show())
    expect(w.shownLog).toHaveLength(1)
    const { title, options } = w.shownLog[0]!
    expect(title).toBe('ZIR-12 Ship push')
    expect(options).toMatchObject({ tag: 'home/ZIR-12', body: 'Bo: Look, @Ada', silent: false, renotify: true })
  })

  it('adds how many are new when there is more than one', async () => {
    const w = loadWorker()
    await w.push(show({ count: 3 }))
    expect(w.shownLog[0]!.options.body).toBe('Bo: Look, @Ada · 3 new')
  })

  it('updates the notification in place, and stays silent when the server says so', async () => {
    const w = loadWorker()
    await w.push(show())
    await w.push(show({ count: 2, alert: false, newest: { kind: 'reply', actor: 'Cy', text: 'Done' } }))
    expect(w.up.size).toBe(1)
    expect(w.up.get('home/ZIR-12')!.options).toMatchObject({ body: 'Cy: Done · 2 new', silent: true, renotify: false })
  })

  it('keeps one notification per issue', async () => {
    const w = loadWorker()
    await w.push(show())
    await w.push(show({ issue: 'ZIR-13', title: 'Other', open: { issue: 'ZIR-13' } }))
    expect([...w.up.keys()].sort()).toEqual(['home/ZIR-12', 'home/ZIR-13'])
  })

  it('removes the notification of that issue on a clear, and only that one', async () => {
    const w = loadWorker()
    await w.push(show())
    await w.push(show({ issue: 'ZIR-13', title: 'Other', open: { issue: 'ZIR-13' } }))
    await w.push({ v: 1, type: 'clear', issue: 'ZIR-12', workspace: HOME })
    expect([...w.up.keys()]).toEqual(['home/ZIR-13'])
  })

  it('keeps two issues with the same key in two workspaces apart', async () => {
    const w = loadWorker()
    await w.push(show())
    await w.push(show({ workspace: 'acme' }))
    await w.push({ v: 1, type: 'clear', issue: 'ZIR-12', workspace: HOME })
    expect([...w.up.keys()]).toEqual(['acme/ZIR-12'])
  })

  it.each([
    ['a version it does not know', { ...show(), v: 2 }],
    ['a type it does not know', { v: 1, type: 'badge', issue: 'ZIR-12' }],
    ['a show without an issue', { ...show(), issue: undefined }],
    ['something that is not an object', 'hello'],
  ])('shows and clears nothing for %s', async (_name, payload) => {
    const w = loadWorker()
    await w.push(show({ issue: 'ZIR-1', open: { issue: 'ZIR-1' } }))
    w.shownLog.length = 0
    await w.push(payload)
    expect(w.shownLog).toHaveLength(0)
    expect(w.up.size).toBe(1)
  })

  it('does nothing when the body is not JSON', async () => {
    const w = loadWorker()
    await w.run('push', {
      data: {
        json: () => {
          throw new SyntaxError('bad')
        },
      },
    })
    await w.run('push', { data: null })
    expect(w.shownLog).toHaveLength(0)
  })
})

/** Shows the notification of a push that opens at `open`, and clicks it. */
const click = async (w: ReturnType<typeof loadWorker>, open: unknown) => {
  const closed = vi.fn()
  await w.push(show({ open }))
  await w.run('notificationclick', { notification: { close: closed, data: w.shownLog.at(-1)!.options.data } })
  return closed
}

describe('clicking a notification', () => {
  it('opens a window at the issue when no Zirkular tab is open, and closes the notification', async () => {
    const w = loadWorker()
    const closed = await click(w, { issue: 'ZIR-12' })
    expect(closed).toHaveBeenCalled()
    expect(w.opened).toEqual([path.issue('ZIR-12')])
  })

  it('opens the request in Decisions when it points at one', async () => {
    const w = loadWorker()
    await click(w, { request: 'r_abc123' })
    expect(w.opened).toEqual([path.decisions('r_abc123')])
  })

  it('focuses an open Zirkular tab and navigates it instead of opening another', async () => {
    const tab = {
      url: ORIGIN + '/my',
      focus: vi.fn(async function (this: any) {
        return this
      }),
      navigate: vi.fn(async () => {}),
    }
    const w = loadWorker([tab])
    await click(w, { issue: 'ZIR-12' })
    expect(tab.focus).toHaveBeenCalled()
    expect(tab.navigate).toHaveBeenCalledWith(ORIGIN + path.issue('ZIR-12'))
    expect(w.opened).toEqual([])
  })

  it('opens a window when the open tab cannot be navigated', async () => {
    const tab = {
      url: ORIGIN + '/my',
      focus: async function (this: any) {
        return this
      },
      navigate: vi.fn(async () => {
        throw new TypeError('uncontrolled client')
      }),
    }
    const w = loadWorker([tab])
    await click(w, { issue: 'ZIR-12' })
    expect(w.opened).toEqual([path.issue('ZIR-12')])
  })

  it('ignores a tab of another origin', async () => {
    const other = { url: 'https://elsewhere.test/', focus: vi.fn(), navigate: vi.fn() }
    const w = loadWorker([other])
    await click(w, { issue: 'ZIR-12' })
    expect(other.focus).not.toHaveBeenCalled()
    expect(w.opened).toEqual([path.issue('ZIR-12')])
  })
})

const ICON = '/icons/icon-192.png'
const PNG = 'data:image/png;base64,'
const by = (actorId: string, over: Record<string, unknown> = {}) => show({ newest: { kind: 'mention', actor: 'Bo', actor_id: actorId, text: 'Look' }, ...over })
const records = (url: string, at = 1) => ({ build: 'b', members: { m_bo: { of: '', url, at } } })
const iconOf = (w: ReturnType<typeof loadWorker>) => w.shownLog.at(-1)!.options.icon

/** Just enough of IndexedDB: a database that may not exist, may hang, or holds `kv` records. */
function fakeDatabases(state: { kv?: Record<string, unknown>; hangs?: boolean; store?: boolean } = {}) {
  let exists = state.kv !== undefined
  const later = (fn: () => void) => queueMicrotask(fn)
  return {
    exists: () => exists,
    indexedDB: {
      open: () => {
        const request: Record<string, any> = {}
        if (state.hangs) return request
        later(() => {
          if (!exists) {
            let aborted = false
            request.transaction = { abort: () => void (aborted = true) }
            request.onupgradeneeded?.()
            exists = !aborted
            if (aborted) return request.onerror?.()
          }
          request.result = {
            close: () => {},
            transaction: () => {
              if (state.store === false) throw new Error('NotFoundError')
              return {
                objectStore: () => ({
                  getAll: (range: { from: string }) => {
                    const get: Record<string, any> = {}
                    later(() => {
                      get.result = Object.entries(state.kv ?? {}).flatMap(([k, v]) => (k.startsWith(range.from) ? [v] : []))
                      get.onsuccess()
                    })
                    return get
                  },
                }),
              }
            },
          }
          request.onsuccess()
        })
        return request
      },
    },
    IDBKeyRange: { bound: (from: string) => ({ from }) },
  }
}

describe('the picture of who wrote', () => {
  it('is the one the page stored for the actor, the most recently drawn of all workspaces', async () => {
    const db = fakeDatabases({ kv: { 'pictures:w1': records(PNG + 'old', 1), 'pictures:w2': records(PNG + 'new', 2), 'replica:w1': records(PNG + 'no', 9) } })
    const w = loadWorker([], db)
    await w.push(by('m_bo'))
    expect(iconOf(w)).toBe(PNG + 'new')
  })

  it.each([
    ['an actor it has no picture of', by('m_who'), { 'pictures:w1': records(PNG) }],
    ['a push from a server that names no id', show(), { 'pictures:w1': records(PNG) }],
    ['a record that is not a picture', by('m_bo'), { 'pictures:w1': records('https://evil.example/x.png') }],
    ['a record of another shape', by('m_bo'), { 'pictures:w1': 'nonsense' }],
  ])('is the Zirkular icon for %s', async (_name, push, kv) => {
    const w = loadWorker([], fakeDatabases({ kv }))
    await w.push(push)
    expect(w.shownLog).toHaveLength(1)
    expect(iconOf(w)).toBe(ICON)
  })

  it('does not create the database when there is none, which the page could then not open', async () => {
    const db = fakeDatabases()
    const w = loadWorker([], db)
    await w.push(by('m_bo'))
    expect(iconOf(w)).toBe(ICON)
    expect(db.exists()).toBe(false)
  })

  it.each([
    ['has no store', fakeDatabases({ kv: {}, store: false })],
    ['is not there at all', undefined],
  ])('shows as before when the database %s', async (_name, db) => {
    const w = loadWorker([], db)
    await w.push(by('m_bo'))
    expect(w.shownLog).toHaveLength(1)
    expect(iconOf(w)).toBe(ICON)
  })

  it('gives up on a database that does not answer, and a clear that comes meanwhile still takes the notification down', async () => {
    vi.useFakeTimers()
    try {
      const w = loadWorker([], fakeDatabases({ hangs: true }))
      const shown = w.push(by('m_bo'))
      const cleared = w.push({ v: 1, type: 'clear', issue: 'ZIR-12', workspace: HOME })
      await vi.advanceTimersByTimeAsync(1_000)
      await Promise.all([shown, cleared])
      expect(w.shownLog).toHaveLength(1)
      expect(iconOf(w)).toBe(ICON)
      expect(w.up.size).toBe(0)
    } finally {
      vi.useRealTimers()
    }
  })
})

const CLOCK = '/icons/clock-mark.png'
type DueCase = { name: string; zone: string; due_at: string; now: string; key: string; count: number; body: string }
/** The same table NotificationRulesTest.kt reads on the phone. */
const DUE = JSON.parse(readFileSync(new URL('../../../android/parity/reminder-words.json', import.meta.url), 'utf8')) as { cases: DueCase[] }

/** A reminder as the server sends it: `text` is for who does not know the kind, and is in the issue's zone. */
const reminder = (c: DueCase) =>
  show({
    issue: c.key,
    title: 'Water the plants',
    count: c.count,
    newest: { kind: 'due', actor: '', actor_id: '', text: 'Due now · 04:44', due_at: Date.parse(c.due_at) },
    open: { issue: c.key },
  })

/** What the worker shows for `payload` on a device in `zone` whose clock says `now`. */
async function shownAt(zone: string, now: string, payload: unknown, databases?: object) {
  const home = process.env.TZ
  vi.useFakeTimers({ toFake: ['Date'] })
  try {
    process.env.TZ = zone
    vi.setSystemTime(new Date(now))
    const w = loadWorker([], { Date, ...databases })
    await w.push(payload)
    return w.shownLog[0]!
  } finally {
    vi.useRealTimers()
    if (home === undefined) delete process.env.TZ
    else process.env.TZ = home
  }
}

describe('a reminder', () => {
  it.each(DUE.cases)('says when it was due by this device: $name', async (c) => {
    const { title, options } = await shownAt(c.zone, c.now, reminder(c))
    expect(title).toBe('Water the plants')
    expect(options.body).toBe(c.body)
  })

  it('has the clock where the face goes, and sounds', async () => {
    const c = DUE.cases[0]!
    const { options } = await shownAt(c.zone, c.now, reminder(c), fakeDatabases({ kv: { 'pictures:w1': records(PNG) } }))
    expect(options).toMatchObject({ icon: CLOCK, tag: `home/${c.key}`, silent: false, renotify: true, data: { open: { issue: c.key }, workspace: HOME } })
  })

  it('has its clock kept for when the server is away', async () => {
    const kept: string[] = []
    const caches = { open: async () => ({ addAll: async (paths: string[]) => void kept.push(...paths) }) }
    await loadWorker([], { caches }).run('install', {})
    expect(kept).toContain(CLOCK)
  })
})

describe('a page asked for while the server is away', () => {
  const shell = new Response('<title>Zirkular</title>')

  /** What a navigation gets, when the network answers `network` and the worker has `kept` of the shell. */
  async function navigate(network: () => Promise<Response>, kept: Response | undefined) {
    const caches = { match: async () => kept, open: async () => ({ put: async () => {} }) }
    const w = loadWorker([], { caches, fetch: network })
    let answer!: Promise<Response>
    w.handlers.fetch!({ request: { method: 'GET', mode: 'navigate', url: ORIGIN + '/home/decisions' }, respondWith: (r: Promise<Response>) => (answer = r) })
    return answer
  }

  it.each([502, 503, 504, 500])('is the kept app, not the error page of a %i', async (status) => {
    expect(await navigate(async () => new Response('bad gateway', { status }), shell)).toBe(shell)
  })

  it('is the error page when nothing is kept', async () => {
    expect((await navigate(async () => new Response('bad gateway', { status: 502 }), undefined)).status).toBe(502)
  })

  it('is the kept app without a connection, and an error when nothing is kept', async () => {
    const offline = async () => Promise.reject(new TypeError('offline'))
    expect(await navigate(offline, shell)).toBe(shell)
    expect((await navigate(offline, undefined)).type).toBe('error')
  })

  it('is what the server says for anything else', async () => {
    expect((await navigate(async () => new Response('no', { status: 404 }), shell)).status).toBe(404)
  })
})

describe('the page kept for when the server is away', () => {
  /** What a navigation to `address` leaves in the cache, when the server answers it with `type`. */
  async function keptAfter(address: string, type: string) {
    const kept: string[] = []
    const caches = { open: async () => ({ put: async (_: string, res: Response) => void kept.push(await res.text()) }) }
    const answer = new Response('body', { headers: { 'content-type': type } })
    const w = loadWorker([], { caches, fetch: async () => answer })
    let answered!: Promise<Response>
    w.handlers.fetch!({ request: { method: 'GET', mode: 'navigate', url: ORIGIN + address }, respondWith: (r: Promise<Response>) => (answered = r) })
    expect(await (await answered).text()).toBe('body')
    await new Promise((done) => setTimeout(done))
    return kept
  }

  it('is the app’s own page', async () => {
    expect(await keptAfter('/home/decisions', 'text/html')).toEqual(['body'])
  })

  it.each([
    ['/start/K7M-4QX', 'text/plain; charset=utf-8'],
    ['/skill.md', 'text/markdown; charset=utf-8'],
    ['/llms.txt', 'text/plain; charset=utf-8'],
  ])('is never %s', async (address, type) => {
    expect(await keptAfter(address, type)).toEqual([])
  })

  it('leaves behind what an older worker kept, which may be such a page', async () => {
    const dropped: string[] = []
    const caches = { keys: async () => ['zirkular-shell-v4'], delete: async (name: string) => void dropped.push(name) }
    await loadWorker([], { caches }).run('activate', {})
    expect(dropped).toEqual(['zirkular-shell-v4'])
  })
})
