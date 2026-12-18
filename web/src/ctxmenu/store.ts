import { create } from 'zustand'
import type { IssueMenuKind } from '../shell/issueMenus'
import { closeMenu, MENU_OPEN_ATTR } from '../ui/menu'

export type CtxOrigin = 'mouse' | 'keyboard' | 'touch'

export type CtxOpen = {
  key: string
  /** Where the menu hangs from: the pointer, or the row for the keyboard. */
  x: number
  y: number
  origin: CtxOrigin
  /** A bottom sheet: on a phone, and after a long press. */
  sheet: boolean
  /** The row or card it was opened on, held highlighted while the menu is open. */
  row: Element
}

/** The open submenu. `inside`: the keyboard is in it, not in the menu it hangs from. */
export type CtxSub = { kind: IssueMenuKind; q: string; active: number; inside: boolean }

type CtxStore = {
  open: CtxOpen | null
  /** The highlighted row of the menu itself; -1 for none. */
  active: number
  sub: CtxSub | null
}

export const useCtx = create<CtxStore>(() => ({ open: null, active: -1, sub: null }))

const set = useCtx.setState

let held: Element | null = null

function hold(row: Element | null) {
  held?.removeAttribute(MENU_OPEN_ATTR)
  row?.setAttribute(MENU_OPEN_ATTR, '')
  held = row
}

export function openCtx(open: CtxOpen) {
  closeMenu()
  hold(open.row)
  // A menu opened from the keyboard starts on its first row; one opened by a pointer on none.
  set({ open, active: open.origin === 'keyboard' ? 0 : -1, sub: null })
}

export function closeCtx() {
  if (!useCtx.getState().open) return
  hold(null)
  set({ open: null, active: -1, sub: null })
}

export const setActive = (active: number) => set({ active })

export const openSub = (kind: IssueMenuKind, inside: boolean, active = -1) => set({ sub: { kind, q: '', active, inside } })

export const closeSub = () => set({ sub: null })

export const setSubInside = (inside: boolean) => set((s) => (s.sub ? { sub: { ...s.sub, inside } } : s))

export const setSubQuery = (q: string) => set((s) => (s.sub ? { sub: { ...s.sub, q, active: 0 } } : s))

export const setSubActive = (active: number) => set((s) => (s.sub ? { sub: { ...s.sub, active } } : s))
