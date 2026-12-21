import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { describe, expect, it, vi } from 'vitest'
import { path } from '../shell/routes'

const SOURCE = readFileSync(new URL('../../public/sw.js', import.meta.url), 'utf8')
const ORIGIN = 'https://zk.test'

type Shown = { title: string; options: Record<string, any> }
type Fake = { tag?: string; close: () => void }

/** Runs sw.js against a fake worker scope: notifications replace by tag as the browser's do. */
function loadWorker(windows: any[] = []) {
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
  runInNewContext(SOURCE, { self: scope, URL, Response, caches: {}, fetch: vi.fn() })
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
  title: 'Ship push',
  count: 1,
  alert: true,
  newest: { kind: 'mention', actor: 'Bo', text: 'Look, @Ada' },
  open: { issue: 'ZIR-12' },
  ...over,
})

describe('the push handler', () => {
  it('shows "<issue> <title>" tagged with the issue, with "<actor>: <text>" and a sound', async () => {
    const w = loadWorker()
    await w.push(show())
    expect(w.shownLog).toHaveLength(1)
    const { title, options } = w.shownLog[0]!
    expect(title).toBe('ZIR-12 Ship push')
    expect(options).toMatchObject({ tag: 'ZIR-12', body: 'Bo: Look, @Ada', silent: false, renotify: true })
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
    expect(w.up.get('ZIR-12')!.options).toMatchObject({ body: 'Cy: Done · 2 new', silent: true, renotify: false })
  })

  it('keeps one notification per issue', async () => {
    const w = loadWorker()
    await w.push(show())
    await w.push(show({ issue: 'ZIR-13', title: 'Other', open: { issue: 'ZIR-13' } }))
    expect([...w.up.keys()].sort()).toEqual(['ZIR-12', 'ZIR-13'])
  })

  it('removes the notification of that issue on a clear, and only that one', async () => {
    const w = loadWorker()
    await w.push(show())
    await w.push(show({ issue: 'ZIR-13', title: 'Other', open: { issue: 'ZIR-13' } }))
    await w.push({ v: 1, type: 'clear', issue: 'ZIR-12' })
    expect([...w.up.keys()]).toEqual(['ZIR-13'])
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

const click = (w: ReturnType<typeof loadWorker>, open: unknown) => {
  const closed = vi.fn()
  return w.run('notificationclick', { notification: { close: closed, data: { open } } }).then(() => closed)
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
