import { create } from 'zustand'

export type Toast = {
  id: number
  message: string
  icon: string
  undo?: () => void
  actionLabel?: string
  /** Names what the message is about: a newer one with the same key takes its place, and `dismissKey` removes it. */
  key?: string
  /** Its button only leads somewhere by its own address: it stays when the workspace is left. */
  stays?: boolean
  leaving: boolean
  /** It has left while a pointer or a finger was on the stack: its place stays empty, so that nothing moves. */
  vacated?: boolean
}

/** Why no message leaves on its time now. */
export type Hold = 'pointer' | 'touch' | 'focus'

const SHORT_MS = 2600
const UNDO_MS = 5000
const LEAVE_MS = 220
const MAX_SHOWN = 3

/** The icon of a toast that says something failed. */
const FAILURE_ICON = 'x'

let hushed = false
let nextId = 1
const timers = new Map<number, ReturnType<typeof setTimeout>>()
const holds = new Set<Hold>()
/** What a message runs when it goes with its button not pressed. */
const unpressed = new Map<number, () => void>()

/** At most once for a message. */
function end(id: number) {
  const run = unpressed.get(id)
  unpressed.delete(id)
  run?.()
}

/** Oldest first: the oldest is at the bottom of the stack, a newer one goes above it. */
type ToastStore = { toasts: Toast[] }

export const useToast = create<ToastStore>(() => ({ toasts: [] }))

const shown = (t: Toast) => !t.leaving && !t.vacated
const patch = (id: number, change: Partial<Toast>) => useToast.setState((s) => ({ toasts: s.toasts.map((t) => (t.id === id ? { ...t, ...change } : t)) }))
const drop = (gone: (t: Toast) => boolean) => useToast.setState((s) => ({ toasts: s.toasts.filter((t) => !gone(t)) }))

function stopClock(id: number) {
  clearTimeout(timers.get(id))
  timers.delete(id)
}

/** The full time of a message, from now. A held stack has no clock. */
function startClock(t: Toast) {
  stopClock(t.id)
  if (!holds.size) timers.set(t.id, setTimeout(() => dismissToast(t.id), t.undo ? UNDO_MS : SHORT_MS))
}

/**
 * For what runs on an answer about a workspace the person has left, until the next task: a success is not said, and a
 * failure comes with nothing to press. An Undo or a Retry would act on the workspace on screen, where keys repeat.
 */
export function hushToasts() {
  hushed = true
  setTimeout(() => (hushed = false), 0)
}

/**
/**
 * Says something. `undo` gives it a button (named `actionLabel`, else Undo), which keeps its full time whatever
 * comes after. `key` names the thing it is about. `gone` runs once the message goes, for whatever reason, with its
 * button not pressed. Returns what takes the message away again, for a change that failed or was taken back.
 */
export function showToast(message: string, icon = 'check', undo?: () => void, actionLabel?: string, key?: string, gone?: () => void): () => void {
  if (hushed) {
    if (icon !== FAILURE_ICON) return () => {}
    undo = actionLabel = undefined
  }
  return put({ message, icon, undo, actionLabel, key }, gone)
}

/**
 * A failure whose button only leads back to where it happened, by its own address: it keeps the button after that
 * workspace was left, as nothing it does lands on the workspace on screen. `key` names the thing that failed.
 */
export function showWayBack(message: string, go: () => void, actionLabel: string, key: string) {
  put({ message, icon: FAILURE_ICON, undo: go, actionLabel, key, stays: true })
}

function put(said: Pick<Toast, 'message' | 'icon' | 'undo' | 'actionLabel' | 'key' | 'stays'>, gone?: () => void): () => void {
  const { message, undo, key } = said
  const { toasts } = useToast.getState()
  // The same thing said again, or a newer word on the same thing, takes the place of the one on screen.
  const same = toasts.find((t) => shown(t) && (key ? t.key === key : !undo && !t.undo && t.message === message))
  const toast: Toast = { ...said, id: same?.id ?? nextId++, leaving: false }
  useToast.setState({ toasts: same ? toasts.map((t) => (t === same ? toast : t)) : [...toasts, toast] })
  if (same) end(same.id)
  if (gone) unpressed.set(toast.id, gone)
  startClock(toast)
  if (!same) makeRoom(toast.id)
  return () => dismissToast(toast.id)
}

/**
 * At most three show. The oldest plain one goes first, never the one just said. A button message only gives way to a
 * newer button message: a plain one shows as a fourth, for its short time.
 */
function makeRoom(newest: number) {
  for (;;) {
    const up = useToast.getState().toasts.filter(shown)
    if (up.length <= MAX_SHOWN) return
    const buttons = up.filter((t) => t.undo)
    const out = up.find((t) => !t.undo && t.id !== newest) ?? (buttons.length > MAX_SHOWN ? buttons[0] : undefined)
    if (!out) return
    dismissToast(out.id)
  }
}

/** Names the message that offers to open a new recurring issue: it goes with the recurrence. */
export const recurrenceToast = (id: string) => `recurrence:${id}`

/** The message of a change that is offered back. It goes when the server refuses the change: there is nothing to undo then. */
export function showUndo(message: string, icon: string, pending: { sent: Promise<boolean>; undo: () => unknown }, key?: string) {
  const withdraw = showToast(message, icon, () => void pending.undo(), undefined, key)
  void pending.sent.then((ok) => ok || withdraw())
}

export function dismissToast(id: number) {
  const t = useToast.getState().toasts.find((t) => t.id === id)
  if (!t || !shown(t)) return
  stopClock(id)
  patch(id, { leaving: true })
  end(id)
  setTimeout(() => {
    if (holds.has('pointer') || holds.has('touch')) patch(id, { leaving: false, vacated: true })
    else drop((t) => t.id === id)
  }, LEAVE_MS)
}

/** The message's button: it goes, and does what it offers. One on its way out takes no press. */
export function pressToast(t: Toast) {
  const up = useToast.getState().toasts.find((x) => x.id === t.id)
  if (!up || !shown(up)) return
  unpressed.delete(up.id)
  dismissToast(up.id)
  up.undo?.()
}

export function dismissKey(key: string) {
  for (const t of useToast.getState().toasts) if (t.key === key) dismissToast(t.id)
}

/** Every message whose button acts on the workspace on screen, on leaving it. A way back stays. */
export function dismissButtons() {
  for (const t of useToast.getState().toasts) if (t.undo && !t.stays) dismissToast(t.id)
}

/** While anything holds the stack, no message leaves on its time. When the last hold ends each gets its full time again. */
export function holdToasts(by: Hold, on: boolean) {
  if (holds.has(by) === on) return
  if (on) {
    holds.add(by)
    for (const id of [...timers.keys()]) stopClock(id)
    return
  }
  holds.delete(by)
  if (!holds.has('pointer') && !holds.has('touch')) drop((t) => !!t.vacated)
  for (const t of useToast.getState().toasts) if (shown(t)) startClock(t)
}

/** For tests: an empty stack with nothing held. Nothing runs for what is dropped. */
export function resetToasts() {
  for (const id of [...timers.keys()]) stopClock(id)
  holds.clear()
  unpressed.clear()
  useToast.setState({ toasts: [] })
}
