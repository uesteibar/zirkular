import { useReplica } from '../replica/store'
import { closeCtx, openCtx, useCtx, type CtxOrigin } from './store'

/** What a context menu hangs from: the list row, the board card and the sub-issue row, all carrying the issue key. */
const ROW = '.row[data-key], .kcard[data-key], .rl-sub-row[data-key]'
const SELECTED_ROW = '.content .row.sel'
const EDITABLE = 'input, textarea, select, [contenteditable=""], [contenteditable="true"]'

const LONG_PRESS_MS = 520
const SLOP_PX = 8
/** A long press is followed by the browser's own contextmenu (Android) and a click on release. */
const ECHO_GUARD_MS = 350
const SWALLOW_MS = 700
const MENU_KEY = 'ContextMenu'
const F10 = 'F10'

const issueKey = (row: Element | null | undefined) => {
  const key = row?.getAttribute('data-key')
  return key && useReplica.getState().view.issues[key] ? key : null
}

let lastOpenAt = 0
let echoes = false
/** A mouse open has no echo: only a long press or a key is followed by a contextmenu event of its own. */
const justOpened = () => echoes && Date.now() - lastOpenAt < ECHO_GUARD_MS

function open(row: Element, key: string, x: number, y: number, origin: CtxOrigin, sheet: boolean) {
  lastOpenAt = Date.now()
  echoes = origin !== 'mouse'
  openCtx({ key, x, y, origin, sheet, row })
}

/** The release of a long press must not be taken as a click on the row under the finger; a new press ends the guard. */
function swallowNextClick() {
  const end = () => {
    document.removeEventListener('click', swallow, true)
    document.removeEventListener('pointerdown', end, true)
  }
  const swallow = (e: Event) => {
    e.preventDefault()
    e.stopImmediatePropagation()
    end()
  }
  document.addEventListener('click', swallow, true)
  document.addEventListener('pointerdown', end, true)
  setTimeout(end, SWALLOW_MS)
}

/**
 * Right click, long press on touch, and Shift+F10 / the Menu key on the focused row, all through
 * delegated listeners: rows and cards need no handler of their own.
 */
export function installContextTriggers(): () => void {
  let pointerType = 'mouse'
  let hovered: Element | null = null
  let press: { timer: number; x: number; y: number; id: number; row: Element } | null = null

  const clearPress = () => {
    if (press) clearTimeout(press.timer)
    press = null
  }

  const onPointerDown = (e: PointerEvent) => {
    pointerType = e.pointerType
    clearPress()
    if (e.pointerType !== 'touch') return
    const row = (e.target as Element).closest(ROW)
    if (!row || !issueKey(row)) return
    const p = { x: e.clientX, y: e.clientY, id: e.pointerId, row, timer: 0 }
    p.timer = window.setTimeout(() => {
      press = null
      const key = issueKey(row)
      if (!key) return
      // The drag layer lifts a card after a shorter press; give it back before the sheet opens.
      document.dispatchEvent(new PointerEvent('pointercancel', { pointerId: p.id, pointerType: 'touch', bubbles: true }))
      swallowNextClick()
      navigator.vibrate?.(8)
      open(row, key, p.x, p.y, 'touch', true)
    }, LONG_PRESS_MS)
    press = p
  }

  const onPointerMove = (e: PointerEvent) => {
    if (press && Math.hypot(e.clientX - press.x, e.clientY - press.y) > SLOP_PX) clearPress()
  }

  const onContextMenu = (e: MouseEvent) => {
    const target = e.target as Element
    if (target.closest(EDITABLE)) return
    const row = target.closest(ROW)
    const key = issueKey(row)
    if (!row || !key) return
    e.preventDefault()
    // The echo of a press already handled (touch long press, or the key below).
    if (justOpened()) return
    const touch = pointerType === 'touch'
    clearPress()
    open(row, key, e.clientX, e.clientY, touch ? 'touch' : 'mouse', touch)
  }

  const onKeyDown = (e: KeyboardEvent) => {
    const isMenuKey = e.key === MENU_KEY || (e.key === F10 && e.shiftKey)
    if (!isMenuKey || useCtx.getState().open) return
    if ((e.target as Element).closest?.(EDITABLE)) return
    const row = document.activeElement?.closest(ROW) ?? document.querySelector(SELECTED_ROW) ?? hovered
    const key = issueKey(row)
    if (!row || !key) return
    e.preventDefault()
    e.stopImmediatePropagation()
    const r = row.getBoundingClientRect()
    open(row, key, r.left + Math.min(r.width / 2, 120), r.top + r.height / 2, 'keyboard', false)
  }

  const onOver = (e: MouseEvent) => {
    hovered = (e.target as Element).closest(ROW)
  }

  document.addEventListener('pointerdown', onPointerDown, true)
  document.addEventListener('pointermove', onPointerMove, true)
  document.addEventListener('pointerup', clearPress, true)
  document.addEventListener('pointercancel', clearPress, true)
  document.addEventListener('contextmenu', onContextMenu, true)
  document.addEventListener('keydown', onKeyDown, true)
  document.addEventListener('mouseover', onOver, true)
  return () => {
    clearPress()
    document.removeEventListener('pointerdown', onPointerDown, true)
    document.removeEventListener('pointermove', onPointerMove, true)
    document.removeEventListener('pointerup', clearPress, true)
    document.removeEventListener('pointercancel', clearPress, true)
    document.removeEventListener('contextmenu', onContextMenu, true)
    document.removeEventListener('keydown', onKeyDown, true)
    document.removeEventListener('mouseover', onOver, true)
    closeCtx()
  }
}
