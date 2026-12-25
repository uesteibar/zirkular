import { useEffect } from 'react'
import { QUIET_FOCUS_ATTR } from './layers'

const TIP_ATTR = 'data-tip'
/** `data-tip-side="right"` puts the tip beside the element, centred on it, instead of above. */
const SIDE_ATTR = 'data-tip-side'
const SIDE_RIGHT = 'right'
/** More to say than a name: the key that does the same, and a line below. Each goes in an element of that class. */
const PARTS = [
  { attr: 'data-tip-key', className: 'tip-key' },
  { attr: 'data-tip-note', className: 'tip-note' },
]
const SIDE_GAP_PX = 8
/** Set on the body while a card or row is being dragged. */
const DRAGGING_CLASS = 'dragging'
const FIRST_DELAY_MS = 350
/** Moving from one tip to the next within this window shows the next at once. */
const WARM_MS = 600
/** A tap is followed by emulated mouse events; they are not a hover. */
const TOUCH_MOUSE_MS = 1000

/** Hover and focus tooltips for every `[data-tip]`, drawn by hand so they look like the prototype's. */
export function Tooltips() {
  useEffect(() => {
    let el: HTMLDivElement | null = null
    let timer: ReturnType<typeof setTimeout> | undefined
    let last = 0
    let target: Element | null = null
    let touchedAt = -TOUCH_MOUSE_MS

    const hide = () => {
      clearTimeout(timer)
      if (el) {
        el.remove()
        el = null
        last = Date.now()
      }
      target = null
    }
    const show = (t: Element) => {
      if (!t.isConnected || document.body.classList.contains(DRAGGING_CLASS)) return
      el = document.createElement('div')
      el.className = 'tip'
      el.setAttribute('role', 'tooltip')
      el.textContent = t.getAttribute(TIP_ATTR)
      for (const { attr, className } of PARTS) {
        const text = t.getAttribute(attr)
        if (text) el.appendChild(Object.assign(document.createElement('span'), { className, textContent: text }))
      }
      document.body.appendChild(el)
      const r = t.getBoundingClientRect()
      if (t.getAttribute(SIDE_ATTR) === SIDE_RIGHT) {
        el.classList.add('tip-right')
        el.style.left = r.right + SIDE_GAP_PX + 'px'
        el.style.top = r.top + (r.height - el.offsetHeight) / 2 + 'px'
        return
      }
      const left = Math.max(8, Math.min(r.left + r.width / 2 - el.offsetWidth / 2, innerWidth - el.offsetWidth - 8))
      let top = r.top - el.offsetHeight - 6
      if (top < 8) top = r.bottom + 6
      el.style.left = left + 'px'
      el.style.top = top + 'px'
    }
    const over = (e: MouseEvent) => {
      if (Date.now() - touchedAt < TOUCH_MOUSE_MS) return
      const t = (e.target as Element).closest?.(`[${TIP_ATTR}]`) ?? null
      if (!t) {
        if (target) hide()
        return
      }
      if (t === target) return
      hide()
      target = t
      timer = setTimeout(() => show(t), Date.now() - last < WARM_MS ? 0 : FIRST_DELAY_MS)
    }
    const focus = (e: FocusEvent) => {
      const t = (e.target as Element).closest?.(`[${TIP_ATTR}]`)
      // A click focuses a button too: only the keyboard asks for a tip, or it would sit on the menu the click opened.
      if (t && (e.target as Element).matches?.(':focus-visible') && !t.hasAttribute(QUIET_FOCUS_ATTR)) {
        hide()
        target = t
        show(t)
      }
    }
    document.addEventListener('mouseover', over)
    document.addEventListener('focusin', focus)
    document.addEventListener('scroll', hide, true)
    const down = (e: PointerEvent) => {
      if (e.pointerType === 'touch') touchedAt = Date.now()
      hide()
    }
    document.addEventListener('pointerdown', down, true)
    return () => {
      hide()
      document.removeEventListener('mouseover', over)
      document.removeEventListener('focusin', focus)
      document.removeEventListener('scroll', hide, true)
      document.removeEventListener('pointerdown', down, true)
    }
  }, [])
  return null
}
