/**
 * Notifications inside the desktop app. The page holds the session, so it follows
 * the server's stream and hands each message to the app, which shows it. Page and
 * app are released apart: an app that does not offer this leaves the page as it
 * is in a browser.
 */
import { api, ApiError } from '../api'
import { goTo } from '../shell/navigator'
import { pictureFor } from './desktopPicture'
import { DUE_KIND, reminderWords } from './reminder'

/** A click on a notification. Matches `OPEN_EVENT` in desktop/src/notifications/message.rs. */
export const OPEN_EVENT = 'zirkular:open'

const STREAM_PATH = '/api/me/notifications/stream'
const RETRY_MIN_MS = 1_000
const RETRY_MAX_MS = 15_000
/** Kept for this window only: a reload makes up what it missed, a fresh start of the app replays nothing. */
const LAST_ID_KEY = 'zk.desktop.lastNotification'

/** What the desktop app says about notifications on this computer. */
export type DesktopNotifications = { state: 'on' | 'off' | 'blocked' } | { state: 'unavailable'; reason: string }

type Invoke = (command: string, args?: Record<string, unknown>) => Promise<unknown>

type Named = { workspace: string; issue: string }

/** What the stream sends, as far as the page reads it: the app checks the rest. */
type StreamMessage =
  | { type: 'up'; issues: Named[] }
  | Show
  | ({ type: 'clear' } & Named)

type Show = { type: 'show'; newest?: { kind?: string; actor_id?: string; text?: string; due_at?: number } } & Named

export const invoker = (): Invoke | undefined =>
  typeof window === 'undefined' ? undefined : (window as Window & { __TAURI_INTERNALS__?: { invoke: Invoke } }).__TAURI_INTERNALS__?.invoke

export const inDesktopApp = (): boolean => invoker() !== undefined

/** `null` in a browser, and in an app that offers no notifications. */
export async function readDesktopNotifications(): Promise<DesktopNotifications | null> {
  const invoke = invoker()
  if (!invoke) return null
  return (invoke('notifications_state') as Promise<DesktopNotifications>).catch(() => null)
}

export function switchDesktopNotifications(on: boolean): Promise<DesktopNotifications> {
  const invoke = invoker()
  if (!invoke) return Promise.reject(new Error('This is not the desktop app'))
  return invoke('set_notifications', { on }) as Promise<DesktopNotifications>
}

let handed: Promise<unknown> = Promise.resolve()

/** One at a time, so that a `clear` never overtakes its `show`. What the app refuses is dropped. */
function hand(command: string, args: () => Record<string, unknown> | Promise<Record<string, unknown>>) {
  const invoke = invoker()
  if (!invoke) return
  next(async () => invoke(command, await args()))
}

function next(step: () => unknown) {
  handed = handed.then(step).catch(() => {})
}

/**
 * A reminder's `text` is the server's, in the issue's zone: the app is handed what this device's clock says. An app from
 * before reminders shows it as it gets it, with the key before the title.
 */
function inDeviceWords(message: Show): Show {
  const { newest } = message
  if (newest?.kind !== DUE_KIND || !newest.due_at) return message
  return { ...message, newest: { ...newest, text: reminderWords(newest.due_at, Date.now()) } }
}

function handMessage(message: StreamMessage) {
  switch (message.type) {
    case 'up':
      return hand('notifications_up', () => ({ issues: message.issues }))
    case 'show':
      // An app that takes no picture ignores it.
      return hand('show_notification', async () => ({ message: inDeviceWords(message), picture: await pictureFor(message) }))
    case 'clear':
      return hand('clear_notification', () => ({ workspace: message.workspace, issue: message.issue }))
  }
}

/** An EventSource cannot change its URL, so a drop closes it and a new one resumes after the last id. */
function followStream(): () => void {
  let source: EventSource | null = null
  let timer: ReturnType<typeof setTimeout> | undefined
  let delay = RETRY_MIN_MS
  let stopped = false

  const stop = () => {
    stopped = true
    source?.close()
    clearTimeout(timer)
  }

  const connect = () => {
    if (stopped) return
    const after = sessionStorage.getItem(LAST_ID_KEY)
    source = new EventSource(after === null ? STREAM_PATH : `${STREAM_PATH}?after=${encodeURIComponent(after)}`)
    source.onopen = () => {
      delay = RETRY_MIN_MS
    }
    source.onmessage = (m) => {
      handMessage(JSON.parse(m.data) as StreamMessage)
      // Only once the app has it: a reload while its picture is being drawn asks for it again.
      next(() => sessionStorage.setItem(LAST_ID_KEY, m.lastEventId))
    }
    source.onerror = () => {
      source?.close()
      source = null
      timer = setTimeout(connect, delay)
      delay = Math.min(delay * 2, RETRY_MAX_MS)
      // The stream carries no status code: ask the API whether the session is still good.
      api.me().catch((e) => {
        if (e instanceof ApiError && e.status === 401) stop()
      })
    }
  }

  connect()
  return stop
}

/** For the whole signed-in session, on every page. Returns how to stop. */
export function startDesktopNotifications(): () => void {
  let stopFollowing: (() => void) | undefined
  let stopped = false
  const open = (event: Event) => {
    // Cancelling tells the app not to load the address: a reload would lose what is half written.
    event.preventDefault()
    goTo((event as CustomEvent<string>).detail)
  }

  void readDesktopNotifications().then((offered) => {
    if (!offered || stopped) return
    window.addEventListener(OPEN_EVENT, open)
    stopFollowing = followStream()
  })

  return () => {
    stopped = true
    stopFollowing?.()
    if (inDesktopApp()) window.removeEventListener(OPEN_EVENT, open)
  }
}

/** Signed out: all of them come down, and nothing is replayed to who signs in next. */
export function endDesktopNotifications(): void {
  if (!inDesktopApp()) return
  sessionStorage.removeItem(LAST_ID_KEY)
  hand('notifications_up', () => ({ issues: [] }))
  // Again once what was still on its way has been handed, and has recorded its id.
  next(() => sessionStorage.removeItem(LAST_ID_KEY))
}
