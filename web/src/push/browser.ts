import { api } from '../api'
import { drawPicturesSoon } from './pictures'

/** What this browser can do about pushes. `blocked` is the browser's own "never" for this site, which only its settings undo. */
export type BrowserPush = 'unsupported' | 'blocked' | 'off' | 'on'

/** Why a browser cannot push, for the words the section says. */
export type Unsupported = 'insecure' | 'missing'

const PERMISSION_GRANTED = 'granted'
const PERMISSION_DENIED = 'denied'
const RELOAD_HINT = 'Zirkular has not finished starting in this tab. Reload the page and try again.'

export function whyUnsupported(): Unsupported | null {
  if (typeof window === 'undefined' || typeof navigator === 'undefined') return 'missing'
  if (!window.isSecureContext) return 'insecure'
  return 'serviceWorker' in navigator && 'PushManager' in window && 'Notification' in window ? null : 'missing'
}

const workerRegistration = () => navigator.serviceWorker.getRegistration()

/** The state of this browser. With `refresh`, a subscription found is registered with the server again: signing out removes its row, and the browser keeps the subscription. */
export async function readBrowserPush(opts: { refresh?: boolean } = {}): Promise<BrowserPush> {
  if (whyUnsupported()) return 'unsupported'
  if (Notification.permission === PERMISSION_DENIED) return 'blocked'
  if (Notification.permission !== PERMISSION_GRANTED) return 'off'
  const sub = await (await workerRegistration())?.pushManager.getSubscription()
  if (!sub) return 'off'
  if (opts.refresh) await register(sub)
  return 'on'
}

/** Asks permission, subscribes against the server's key and registers where to push. */
export async function turnOnBrowserPush(): Promise<BrowserPush> {
  const registration = await workerRegistration()
  if (!registration) throw new Error(RELOAD_HINT)
  if ((await Notification.requestPermission()) !== PERMISSION_GRANTED) return readBrowserPush()
  const { vapid_public_key } = await api.pushConfig()
  const sub = await registration.pushManager.subscribe({
    userVisibleOnly: true,
    applicationServerKey: vapidKeyBytes(vapid_public_key),
  })
  await register(sub)
  drawPicturesSoon()
  return 'on'
}

export async function turnOffBrowserPush(): Promise<BrowserPush> {
  const sub = await (await workerRegistration())?.pushManager.getSubscription()
  if (sub) {
    await sub.unsubscribe()
    await api.removeBrowser(sub.endpoint)
  }
  return 'off'
}

function register(sub: PushSubscription) {
  const { endpoint, keys } = sub.toJSON()
  return api.registerBrowser({ endpoint: endpoint ?? sub.endpoint, p256dh: keys?.p256dh ?? '', auth: keys?.auth ?? '', name: browserName(navigator.userAgent) })
}

/** The server's key is base64url; `subscribe` wants the bytes. */
export function vapidKeyBytes(key: string): Uint8Array<ArrayBuffer> {
  const raw = atob(key.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(key.length / 4) * 4, '='))
  const bytes = new Uint8Array(raw.length)
  for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i)
  return bytes
}

// Order matters: Edge and Opera say "Chrome" too, and every Chromium and iOS browser says "Safari".
const BROWSERS: [RegExp, string][] = [
  [/Edg(e|A|iOS)?\//, 'Edge'],
  [/OPR\/|Opera/, 'Opera'],
  [/Firefox\/|FxiOS\//, 'Firefox'],
  [/Chrome\/|CriOS\//, 'Chrome'],
  [/Safari\//, 'Safari'],
]
// iPhone and iPad say "like Mac OS X", and Android says "Linux".
const SYSTEMS: [RegExp, string][] = [
  [/Android/, 'Android'],
  [/iPhone|iPad|iPod/, 'iOS'],
  [/Windows/, 'Windows'],
  [/CrOS/, 'ChromeOS'],
  [/Mac OS X|Macintosh/, 'macOS'],
  [/Linux|X11/, 'Linux'],
]

/** "Firefox on Linux": what the account's list of browsers would call this one. */
export function browserName(userAgent: string): string {
  const browser = BROWSERS.find(([re]) => re.test(userAgent))?.[1] ?? 'Browser'
  const system = SYSTEMS.find(([re]) => re.test(userAgent))?.[1]
  return system ? `${browser} on ${system}` : browser
}
