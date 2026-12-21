import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { browserName, readBrowserPush, turnOffBrowserPush, turnOnBrowserPush, vapidKeyBytes } from './browser'

const KEY_BYTES = Uint8Array.from([4, 251, 255, 62, 1, 2, 3])
// base64url of KEY_BYTES: "-" and "_" stand for "+" and "/", and there is no padding.
const KEY = 'BPv_PgECAw'
const SUB = { endpoint: 'https://push.example/s/abc', keys: { p256dh: 'p256-key', auth: 'auth-secret' } }
const FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0'

type Stub = { permission?: NotificationPermission; subscription?: typeof SUB | null; push?: boolean; secure?: boolean; worker?: boolean }

/** A browser: the page globals the module reads, and the server's answers. */
function browser(o: Stub = {}) {
  const sub = { ...SUB, toJSON: () => SUB, unsubscribe: vi.fn(async () => true) }
  const state = { sub: o.subscription === null ? null : o.subscription ? sub : null }
  const pushManager = {
    getSubscription: vi.fn(async () => state.sub),
    subscribe: vi.fn(async (_options: { userVisibleOnly: boolean; applicationServerKey: Uint8Array }) => (state.sub = sub)),
  }
  sub.unsubscribe.mockImplementation(async () => ((state.sub = null), true))
  const nav: Record<string, unknown> = { userAgent: FIREFOX }
  if (o.worker !== false) {
    nav.serviceWorker = { getRegistration: vi.fn(async () => ({ pushManager })) }
  }
  const notification = {
    permission: o.permission ?? 'default',
    requestPermission: vi.fn(async () => notification.permission),
  }
  const win: Record<string, unknown> = { isSecureContext: o.secure !== false, Notification: notification }
  if (o.push !== false) win.PushManager = class {}
  vi.stubGlobal('navigator', nav)
  vi.stubGlobal('window', win)
  vi.stubGlobal('Notification', notification)
  const calls: { method: string; path: string; body: unknown }[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path: string, init?: RequestInit) => {
      calls.push({ method: init?.method ?? 'GET', path, body: init?.body ? JSON.parse(String(init.body)) : undefined })
      if (path === '/api/push/config') return new Response(JSON.stringify({ vapid_public_key: KEY }), { status: 200 })
      return init?.method === 'DELETE' ? new Response(null, { status: 204 }) : new Response('{}', { status: 200 })
    }),
  )
  return { pushManager, sub, notification, calls }
}

beforeEach(() => vi.unstubAllGlobals())
afterEach(() => vi.unstubAllGlobals())

describe('turning browser notifications on', () => {
  it('asks permission, subscribes with the server key, and tells the server where to push', async () => {
    const b = browser({ permission: 'default' })
    b.notification.requestPermission.mockImplementation(async () => (b.notification.permission = 'granted'))
    await expect(turnOnBrowserPush()).resolves.toBe('on')
    expect(b.pushManager.subscribe).toHaveBeenCalledTimes(1)
    const options = b.pushManager.subscribe.mock.calls[0]![0]
    expect(options.userVisibleOnly).toBe(true)
    expect(Array.from(options.applicationServerKey)).toEqual(Array.from(KEY_BYTES))
    const put = b.calls.find((c) => c.method === 'PUT')!
    expect(put.path).toBe('/api/me/push/browsers')
    expect(put.body).toEqual({ endpoint: SUB.endpoint, p256dh: 'p256-key', auth: 'auth-secret', name: 'Firefox on Linux' })
  })

  it('stops at a refused permission: no subscription, nothing sent, and the state is blocked', async () => {
    const b = browser({ permission: 'default' })
    b.notification.requestPermission.mockImplementation(async () => (b.notification.permission = 'denied'))
    await expect(turnOnBrowserPush()).resolves.toBe('blocked')
    expect(b.pushManager.subscribe).not.toHaveBeenCalled()
    expect(b.calls.filter((c) => c.method === 'PUT')).toEqual([])
  })

  it('says to reload when the service worker is not running, and sends nothing', async () => {
    const b = browser({ permission: 'granted' })
    ;(navigator.serviceWorker as any).getRegistration = async () => undefined
    await expect(turnOnBrowserPush()).rejects.toThrow(/reload/i)
    expect(b.calls).toEqual([])
  })
})

describe('turning browser notifications off', () => {
  it('unsubscribes the browser, then tells the server to forget the endpoint', async () => {
    const b = browser({ permission: 'granted', subscription: SUB })
    await expect(turnOffBrowserPush()).resolves.toBe('off')
    expect(b.sub.unsubscribe).toHaveBeenCalled()
    expect(b.calls).toEqual([{ method: 'DELETE', path: '/api/me/push/browsers', body: { endpoint: SUB.endpoint } }])
  })

  it('has nothing to tell the server when the browser was not subscribed', async () => {
    const b = browser({ permission: 'granted', subscription: null })
    await expect(turnOffBrowserPush()).resolves.toBe('off')
    expect(b.calls).toEqual([])
  })
})

describe('reading the state of this browser', () => {
  it.each<[string, Stub, string]>([
    ['on, when permitted and subscribed', { permission: 'granted', subscription: SUB }, 'on'],
    ['off, when permitted but not subscribed', { permission: 'granted', subscription: null }, 'off'],
    ['off, when never asked', { permission: 'default' }, 'off'],
    ['blocked, when the browser denied it', { permission: 'denied' }, 'blocked'],
    ['unsupported, without PushManager', { push: false }, 'unsupported'],
    ['unsupported, without a service worker', { worker: false }, 'unsupported'],
    ['unsupported, outside a secure context', { secure: false }, 'unsupported'],
  ])('is %s', async (_name, stub, expected) => {
    browser(stub)
    expect(await readBrowserPush()).toBe(expected)
  })

  it('registers a subscription it finds again, so a session that signed out and in keeps its pushes', async () => {
    const b = browser({ permission: 'granted', subscription: SUB })
    await readBrowserPush({ refresh: true })
    expect(b.calls.map((c) => `${c.method} ${c.path}`)).toEqual(['PUT /api/me/push/browsers'])
  })

  it('does not register anything when only reading', async () => {
    const b = browser({ permission: 'granted', subscription: SUB })
    await readBrowserPush()
    expect(b.calls).toEqual([])
  })
})

describe('the key', () => {
  it('turns base64url into bytes', () => {
    expect(Array.from(vapidKeyBytes(KEY))).toEqual(Array.from(KEY_BYTES))
  })
})

describe('the name of a browser', () => {
  it.each([
    [FIREFOX, 'Firefox on Linux'],
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15', 'Safari on macOS'],
    ['Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36', 'Chrome on Windows'],
    ['Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36 Edg/126.0.0.0', 'Edge on Windows'],
    ['Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36', 'Chrome on Linux'],
    ['Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36', 'Chrome on Android'],
    ['Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1', 'Safari on iOS'],
    ['something odd', 'Browser'],
  ])('%s is %s', (ua, name) => {
    expect(browserName(ua)).toBe(name)
  })
})
