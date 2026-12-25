import { create } from 'zustand'

export type Toast = { id: number; message: string; icon: string; undo?: () => void; actionLabel?: string; leaving: boolean }

const SHORT_MS = 2600
const UNDO_MS = 5000
const LEAVE_MS = 220

/** The icon of a toast that says something failed. */
const FAILURE_ICON = 'x'

let hushed = false
let nextId = 1
let timer: ReturnType<typeof setTimeout> | undefined
/** What the toast on screen runs when it goes with its button not pressed. */
let unpressed: (() => void) | undefined

/** At most once for a toast. */
function end() {
  const run = unpressed
  unpressed = undefined
  run?.()
}

type ToastStore = { toast: Toast | null }

export const useToast = create<ToastStore>(() => ({ toast: null }))

/**
 * For what runs on an answer about a workspace the person has left, until the next task: a success is not said, and a
 * failure comes with nothing to press. An Undo or a Retry would act on the workspace on screen, where keys repeat.
 */
export function hushToasts() {
  hushed = true
  setTimeout(() => (hushed = false), 0)
}

/**
 * One toast at a time, like the prototype: a new one replaces the old. `gone` runs when it goes, in time or replaced, with
 * its Undo not pressed.
 */
export function showToast(message: string, icon = 'check', undo?: () => void, actionLabel?: string, gone?: () => void) {
  if (hushed) {
    if (icon !== FAILURE_ICON) return
    undo = actionLabel = undefined
  }
  put(message, icon, undo, actionLabel, gone)
}

/**
 * A failure whose button only leads back to where it happened, by its own address: it keeps the button after that
 * workspace was left, as nothing it does lands on the workspace on screen.
 */
export function showWayBack(message: string, go: () => void, actionLabel: string) {
  put(message, FAILURE_ICON, go, actionLabel)
}

function put(message: string, icon: string, undo?: () => void, actionLabel?: string, gone?: () => void) {
  clearTimeout(timer)
  end()
  unpressed = gone
  const id = nextId++
  useToast.setState({ toast: { id, message, icon, undo, actionLabel, leaving: false } })
  timer = setTimeout(() => dismissToast(id), undo ? UNDO_MS : SHORT_MS)
}

export function dismissToast(id?: number) {
  const t = useToast.getState().toast
  if (!t || (id !== undefined && t.id !== id)) return
  end()
  useToast.setState({ toast: { ...t, leaving: true } })
  setTimeout(() => {
    if (useToast.getState().toast?.id === t.id) useToast.setState({ toast: null })
  }, LEAVE_MS)
}

/** The toast's button: it goes, and does what it offers. */
export function pressToast(t: Toast) {
  if (useToast.getState().toast?.id === t.id) unpressed = undefined
  dismissToast(t.id)
  t.undo?.()
}
