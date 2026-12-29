/**
 * The one rule for focus and layers (menus, pickers, popovers, dialogs, sheets). A layer is known by
 * its role, so a new one gets the rule by having one:
 *
 * - when it closes and the focus was lost with it, the focus goes back to what opened it, or to the
 *   nearest thing that stands for that;
 * - while a modal dialog is open, Tab and Shift+Tab stay in the top layer.
 */
import { MENU_OPEN_ATTR } from './menu'

export const LAYER = '[role="dialog"], [role="alertdialog"], [role="menu"]'
/** A menu typed into from an editor leaves the caret where it is, open or closed. */
export const KEEPS_CARET_ATTR = 'data-keeps-caret'
/** Set on a control given the focus back after a pointer: it takes no ring and no tooltip. */
export const QUIET_FOCUS_ATTR = 'data-quiet-focus'
const TEXT_FIELD = 'input:not([type="checkbox"]):not([type="radio"]):not([type="button"]), textarea, select, [contenteditable]:not([contenteditable="false"])'
const FOCUSABLE = 'a[href], button, input, select, textarea, summary, [tabindex], [contenteditable]:not([contenteditable="false"])'
const TOUCH = '(pointer: coarse)'
const HISTORY = 30

/** An element, and enough to find what stands for it once it was drawn again. */
type Ref = { el: HTMLElement; key?: string; menu?: string }
type Layer = { el: Element; opener: Ref | null; path: string }

const refOf = (el: HTMLElement): Ref => ({
  el,
  key: el.closest<HTMLElement>('[data-key]')?.dataset.key,
  menu: el.closest<HTMLElement>('[data-menu]')?.dataset.menu,
})

/** Can take the focus: not disabled, and drawn (the desktop and phone copies of a control are both in the page). */
const usable = (el: Element | null | undefined): el is HTMLElement =>
  !!el && el.isConnected && !el.matches(':disabled') && !el.closest('[inert], [hidden]') && (el.checkVisibility?.({ visibilityProperty: true }) ?? true)

/** The opener; else the same control of the same issue, else its card or row, else the page. */
function resolve(ref: Ref | null): HTMLElement | null {
  if (ref && usable(ref.el) && ref.el.matches(FOCUSABLE)) return ref.el
  const item = ref?.key ? `.content [data-key="${CSS_escape(ref.key)}"]` : null
  const control = ref?.menu ? `[data-menu="${ref.menu}"]` : null
  const first = (selector: string | null) => (selector ? [...document.querySelectorAll(selector)].find(usable) : undefined)
  const found = first(control && (item ? `${item} ${control}` : `#main ${control}`)) ?? first(item)
  if (found) return found
  const page = document.getElementById('main') ?? document.querySelector('main')
  page?.setAttribute('tabindex', '-1')
  return page
}

const CSS_escape = (v: string) => v.replace(/["\\]/g, '\\$&')

const lost = (closed?: Element) => {
  const at = document.activeElement
  return !at || at === document.body || !!closed?.contains(at)
}

/** Whether something floats over the page: a dialog, a sheet or a menu that is drawn. */
export const layerOpen = () => [...document.querySelectorAll(LAYER)].some(usable)

/** Whether a field has the focus: they write. */
export const inField = () => !!document.activeElement?.matches(TEXT_FIELD)

function tabbable(scope: Element) {
  return [...scope.querySelectorAll<HTMLElement>(FOCUSABLE)].filter((el) => el.tabIndex >= 0 && usable(el))
}

export function installLayers(): () => void {
  let open: Layer[] = []
  let closed: Layer[] = []
  /** What the user last acted on, newest last: a layer opened next was opened from there. */
  let seen: (Ref | null)[] = []
  let pointer = false
  /** What was given the focus back, until the user acts again: it may still be drawn anew. */
  let held: Ref | null = null

  const note = (el: HTMLElement | null) => {
    seen.push(el && refOf(el))
    if (seen.length > HISTORY) seen.shift()
  }

  const openerFor = (layer: Element): Ref | null => {
    const marked = [...document.querySelectorAll<HTMLElement>(`[${MENU_OPEN_ATTR}]`)].find((el) => !el.closest(LAYER))
    if (marked) return refOf(marked)
    let ref: Ref | null = null
    for (let i = seen.length - 1; i >= 0; i--) {
      if (seen[i] && layer.contains(seen[i]!.el)) continue
      ref = seen[i]!
      break
    }
    // Acted on inside a layer that is gone, a menu that opened this dialog: its opener is ours.
    for (let i = closed.length - 1; i >= 0 && ref; i--) if (closed[i]!.el.contains(ref.el)) ref = closed[i]!.opener
    return ref
  }

  const give = (ref: Ref | null) => {
    const to = resolve(ref)
    if (!to || (window.matchMedia?.(TOUCH).matches && to.matches(TEXT_FIELD))) return
    if (pointer) {
      to.setAttribute(QUIET_FOCUS_ATTR, '')
      to.addEventListener('blur', () => to.removeAttribute(QUIET_FOCUS_ATTR), { once: true })
    }
    held = ref
    to.focus({ preventScroll: true })
    // Drawn again somewhere else: a card that changed column.
    if (ref && to !== ref.el) to.scrollIntoView?.({ block: 'nearest', inline: 'nearest' })
  }

  const restore = (layer: Layer) => {
    if (!lost(layer.el) || window.location.pathname !== layer.path) return
    const top = open[open.length - 1]
    // Another layer is up (a menu that opened a dialog): only what is part of it may take the focus.
    if (top && !(layer.opener && top.el.contains(layer.opener.el))) return
    give(layer.opener)
  }

  const scan = () => {
    const gone = open.filter((l) => !l.el.isConnected)
    open = open.filter((l) => l.el.isConnected)
    closed = [...closed, ...gone].slice(-HISTORY)
    for (const el of document.querySelectorAll(LAYER)) {
      if (el.hasAttribute(KEEPS_CARET_ATTR) || open.some((l) => l.el === el)) continue
      open.push({ el, opener: openerFor(el), path: window.location.pathname })
    }
    // A task later, so a layer or an editor the pick opened has taken the focus by then.
    if (gone.length) setTimeout(() => gone.forEach(restore))
    else if (held && !held.el.isConnected && lost()) give(held)
  }
  const observer = new MutationObserver(scan)
  observer.observe(document.body, { childList: true, subtree: true })

  const onKeyDown = () => {
    pointer = false
    held = null
    const at = document.activeElement
    if (at instanceof HTMLElement && at !== document.body) note(at)
    document.querySelector(`[${QUIET_FOCUS_ATTR}]`)?.removeAttribute(QUIET_FOCUS_ATTR)
  }
  const onPointerDown = (e: Event) => {
    pointer = true
    held = null
    // A row of a menu that takes no focus still says which menu was acted on.
    note((e.target as Element).closest?.<HTMLElement>(`${FOCUSABLE}, ${LAYER}`) ?? null)
  }
  const onFocus = (e: Event) => {
    if (e.target instanceof HTMLElement) note(e.target)
  }
  const onTab = (e: KeyboardEvent) => {
    if (e.key !== 'Tab' || e.defaultPrevented || e.altKey || e.ctrlKey || e.metaKey) return
    scan()
    const top = open[open.length - 1]
    if (!top || !open.some((l) => l.el.getAttribute('aria-modal') === 'true')) return
    const all = tabbable(top.el)
    const first = all[0]
    const last = all[all.length - 1]
    const at = document.activeElement
    const to = !top.el.contains(at) ? (e.shiftKey ? last : first) : e.shiftKey && at === first ? last : !e.shiftKey && at === last ? first : null
    if (!to) return
    e.preventDefault()
    to.focus()
  }

  window.addEventListener('keydown', onKeyDown, true)
  window.addEventListener('pointerdown', onPointerDown, true)
  window.addEventListener('focusin', onFocus, true)
  window.addEventListener('keydown', onTab)
  return () => {
    observer.disconnect()
    window.removeEventListener('keydown', onKeyDown, true)
    window.removeEventListener('pointerdown', onPointerDown, true)
    window.removeEventListener('focusin', onFocus, true)
    window.removeEventListener('keydown', onTab)
    seen = []
    closed = []
  }
}
