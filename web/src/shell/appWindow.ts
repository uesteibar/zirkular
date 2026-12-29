/**
 * The desktop app's window. An app that offers it leaves its title bar to the page:
 * the page draws the bar, and the window moves by it. Page and app are released
 * apart, so an app that does not offer it leaves the page as it is in a browser.
 */
import { create } from 'zustand'
import type { Release } from '../api'
import { invoker } from '../push/desktop'

/** What the app sets before any script of the page. Matches desktop/src. An older app gives no `releases`. */
type Offer = { topBar?: number; os: Os; fullscreen: boolean; releases?: Release[] }
type Os = 'mac' | 'linux'

export type AppWindow = {
  /** `null` outside an app that says it. */
  os: Os | null
  /** The page's bar is the window's title bar. */
  topBar: boolean
  fullscreen: boolean
}

/** The window went into full screen or out of it. */
export const FULLSCREEN_EVENT = 'zirkular:fullscreen'

const COMMAND = { useTopBar: 'use_top_bar', move: 'move_window', zoom: 'zoom_window', changeServer: 'change_server' } as const

/** The Mac's window buttons lie over the page: app.css keeps their place free. */
const BUTTONS_CLASS = 'win-buttons'
/** Less than this is a click by an unsteady hand. */
const DRAG_PX = 3
const CONTROLS = 'button, a, input'

const offer = () => (window as Window & { __ZIRKULAR_APP__?: Offer }).__ZIRKULAR_APP__

/** The releases of the Mac app that this page is in, newest first. The Linux app gives a list too, which is not its own. */
export function macReleases(): Release[] {
  const app = offer()
  return app?.os === 'mac' ? (app.releases ?? []) : []
}

export const useAppWindow = create<AppWindow>(() => ({ os: null, topBar: false, fullscreen: false }))

/** Whether the keys here are a Mac's: ⌘ where others have Ctrl. */
export function onMac(): boolean {
  const { os } = useAppWindow.getState()
  return os ? os === 'mac' : /Mac/.test(navigator.userAgent)
}

function run(command: string): Promise<unknown> {
  const invoke = invoker()
  return invoke ? invoke(command) : Promise.reject(new Error('This is not the desktop app'))
}

/** What the app refuses changes nothing in the page. */
const tryTo = (command: string) => void run(command).catch(() => {})

/** Before the first frame, so that nothing is drawn under the window buttons. */
export function startAppWindow(): () => void {
  const app = offer()
  if (!app) return () => {}
  const unfollow = useAppWindow.subscribe(({ os, topBar, fullscreen }) =>
    document.documentElement.classList.toggle(BUTTONS_CLASS, os === 'mac' && topBar && !fullscreen),
  )
  useAppWindow.setState({ os: app.os, topBar: Boolean(app.topBar), fullscreen: app.fullscreen })
  if (app.topBar) void run(COMMAND.useTopBar).catch(() => useAppWindow.setState({ topBar: false }))

  const turn = (e: Event) => useAppWindow.setState({ fullscreen: (e as CustomEvent<boolean>).detail })
  window.addEventListener(FULLSCREEN_EVENT, turn)
  return () => {
    unfollow()
    window.removeEventListener(FULLSCREEN_EVENT, turn)
    document.documentElement.classList.remove(BUTTONS_CLASS)
  }
}

export const CHANGE_SERVER_LABEL = 'Change server…'

/** The Linux app hides its menu bar under the page's bar, so the page has this. The Mac app keeps its menu bar. */
export const offersChangeServer = (os: Os | null): boolean => os === 'linux'

export const changeServer = () => tryTo(COMMAND.changeServer)

const holdsWindow = (e: MouseEvent) =>
  e.button === 0 && useAppWindow.getState().topBar && !(e.target as Element).closest(CONTROLS)

function press(e: PointerEvent) {
  if (!holdsWindow(e)) return
  const { clientX, clientY } = e
  const done = new AbortController()
  const { signal } = done
  const move = (at: PointerEvent) => {
    if (Math.hypot(at.clientX - clientX, at.clientY - clientY) < DRAG_PX) return
    done.abort()
    tryTo(COMMAND.move)
  }
  window.addEventListener('pointermove', move, { signal })
  window.addEventListener('pointerup', () => done.abort(), { signal })
  window.addEventListener('pointercancel', () => done.abort(), { signal })
}

function zoom(e: MouseEvent) {
  if (holdsWindow(e)) tryTo(COMMAND.zoom)
}

/**
 * For a part of the page that stands where the title bar was: its empty places move the window. It listens to the
 * element and not through React, whose events go by who drew a thing: it would miss the title that a page draws in
 * the bar, and hear a panel that a button of the bar opened somewhere else.
 */
export const windowHandle = {
  ref(el: HTMLElement | null) {
    if (!el) return
    const gone = new AbortController()
    const { signal } = gone
    el.addEventListener('pointerdown', press, { signal })
    el.addEventListener('dblclick', zoom, { signal })
    return () => gone.abort()
  },
}
