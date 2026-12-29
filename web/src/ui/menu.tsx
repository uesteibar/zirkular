import { useEffect, useLayoutEffect, useReducer, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { create } from 'zustand'
import { useReplica } from '../replica/store'
import { Icon } from './icons'
import { boundsFor, listHeightOnRow, popoverLeft } from './place'
import { isMobile } from './state'
import { trackKeyboard } from './viewport'
import { useEscapeLayer, whenTopLayer } from './useEscape'

export type MenuItem = {
  id: string
  label: string
  /** A quiet second line under the label. */
  sub?: string
  /** Its texts take the lines they need, where the others end in an ellipsis. */
  wraps?: boolean
  lead?: ReactNode
  hint?: string
  group?: string
  create?: boolean
  /** Shown but not pickable. `reason` is its tooltip. */
  disabled?: boolean
  reason?: string
  /** A short gray line at the right of the row, where a touch screen has no tooltip to read. */
  note?: string
  /** How much waits behind the row. It takes the place of the note. */
  count?: number
  /** A thin line above the row, between two sets of actions. */
  divided?: boolean
  /** Extra text the filter matches besides the label, like a project key. */
  search?: string
  /** Picking it leaves the menu open. */
  stays?: boolean
  /** Picking it opens another list in place of this one: no checkbox, and an arrow at its end. */
  opens?: boolean
}

export type MenuConfig = {
  /** Same sig closing then pressing again within a beat does not reopen. */
  sig: string
  kind: 'pick' | 'mention'
  title: string
  items: MenuItem[]
  selected: () => string[]
  multi?: boolean
  search?: boolean
  /** On a phone the search field waits for a tap: its keyboard would cover the rows. */
  quietSearch?: boolean
  placeholder?: string
  shortcut?: string
  onPick: (id: string) => void
  /** Offered as "Create label …" when the typed text matches nothing. */
  onCreate?: (text: string) => void
  /** The text of that row; defaults to Create label “…”. */
  createLabel?: (text: string) => string
  /** The row of the current value starts highlighted, so Enter keeps it. */
  startOnSelected?: boolean
  /** Called when the menu closes, so a dialog can take the focus back. */
  onClose?: () => void
  /** Items can change while open (a label was just created), and with what is typed. */
  itemsNow?: (typed: string) => MenuItem[]
  /** Calls back when `itemsNow` has something new that the replica does not know of. Returns how to stop. */
  onItemsChange?: (changed: () => void) => () => void
  /** Shows no more rows than this once the query has been applied. */
  maxItems?: number
  /** A part under the rows with its own controls, or null. Its changes are told by `onItemsChange`. */
  footer?: () => ReactNode
  /** The list this one was opened from: its title becomes the way back, and so is Backspace with nothing typed. */
  onBack?: () => void
  /** Escape is about to close the menu. */
  onEscape?: () => void
}

type OpenMenu = MenuConfig & { anchor: DOMRect; q: string; active: number }

type MenuStore = {
  menu: OpenMenu | null
  lastClosed: { sig: string; at: number } | null
}

export const useMenu = create<MenuStore>(() => ({ menu: null, lastClosed: null }))

/** The vertical padding of `.menu-list`. */
const LIST_PAD_PX = 4
const REOPEN_GUARD_MS = 250
/** Where typing `@` opens the mention menu: a press there only closes it, and the caret stays. */
const MENTION_HOSTS = '.ed-desc, .ed-comment'

/** Marks the control whose menu is open, so it reads as pressed until the menu closes. */
export const MENU_OPEN_ATTR = 'data-menu-open'
let opener: Element | null = null

function isElement(el: Element | null): el is Element {
  return typeof Element !== 'undefined' && el instanceof Element
}

/** Marks a real control as the menu's opener; a virtual anchor (a caret rect) marks nothing and clears the last one. */
function markOpener(el: Element | null) {
  if (isElement(opener)) opener.removeAttribute(MENU_OPEN_ATTR)
  opener = isElement(el) ? el : null
  opener?.setAttribute(MENU_OPEN_ATTR, '')
}

/** Pressing the opener of a menu that just closed (the press that closed it) must not reopen it. */
export function openMenu(anchor: Element, cfg: MenuConfig) {
  const { lastClosed, menu: open } = useMenu.getState()
  if (lastClosed && lastClosed.sig === cfg.sig && Date.now() - lastClosed.at < REOPEN_GUARD_MS) return
  const current = cfg.startOnSelected ? cfg.selected()[0] : undefined
  const active = Math.max(0, current === undefined ? 0 : cfg.items.findIndex((x) => x.id === current))
  markOpener(anchor)
  // A pick can take the opener away while its menu is open: the next list hangs where this one did.
  const at = open && anchor.isConnected === false ? open.anchor : anchor.getBoundingClientRect()
  useMenu.setState({ menu: { ...cfg, anchor: at, q: '', active } })
}

export function closeMenu() {
  const { menu } = useMenu.getState()
  if (!menu) return
  markOpener(null)
  useMenu.setState({ menu: null, lastClosed: { sig: menu.sig, at: Date.now() } })
  menu.onClose?.()
}

export function setMenuQuery(q: string) {
  useMenu.setState((s) => (s.menu ? { menu: { ...s.menu, q, active: 0 } } : s))
}

export const menuSig = () => useMenu.getState().menu?.sig

export const menuIsOpen = (kind?: MenuConfig['kind']) => {
  const m = useMenu.getState().menu
  return !!m && (!kind || m.kind === kind)
}

/** The rows a typed filter leaves, plus "Create …" when `onCreate` is set and nothing matches the text exactly. */
export function filterItems(m: MenuConfig, text: string): MenuItem[] {
  const q = text.toLowerCase().trim()
  const base = m.itemsNow ? m.itemsNow(q) : m.items
  const items = base.filter((x) => !q || x.label.toLowerCase().includes(q) || !!x.search?.toLowerCase().includes(q)).slice(0, m.maxItems)
  if (m.onCreate && q && !base.some((x) => x.label.toLowerCase() === q)) {
    items.push({ id: '__create', label: m.createLabel ? m.createLabel(text.trim()) : `Create label “${text.trim()}”`, lead: <Icon name="plus" size="sm" />, create: true })
  }
  return items
}

function pick(m: OpenMenu, item: MenuItem) {
  if (item.disabled) return
  if (item.create) m.onCreate?.(m.q.trim())
  else m.onPick(item.id)
  if (item.stays) return
  if (m.multi) useMenu.setState((s) => (s.menu ? { menu: { ...s.menu, q: '', active: s.menu.active } } : s))
  else closeMenu()
}

/** The one open menu. Mounted once, near the root. */
export function MenuHost() {
  const menu = useMenu((s) => s.menu)
  // The selection comes from the replica, so a pick shows its check at once.
  useReplica((s) => s.view)
  if (!menu) return null
  return <MenuView menu={menu} />
}

/** Backspace with nothing typed leads back to the list this one was opened from. */
const goesBack = (e: KeyboardEvent, m: OpenMenu) => e.key === 'Backspace' && !!m.onBack && !m.q

function MenuView({ menu }: { menu: OpenMenu }) {
  const isTop = useEscapeLayer()
  const ref = useRef<HTMLDivElement>(null)
  const inputRef = useRef<HTMLInputElement>(null)
  const [pos, setPos] = useState<{ left: number; top: number; bottom: number; up: boolean } | null>(null)
  const sheet = isMobile() && menu.kind !== 'mention'
  const items = filterItems(menu, menu.q)
  const active = Math.min(menu.active, Math.max(0, items.length - 1))
  const footer = menu.footer?.()
  const live = new Set(menu.selected())
  const [, redraw] = useReducer((n: number) => n + 1, 0)
  useEffect(() => menu.onItemsChange?.(redraw), [menu.onItemsChange])

  useLayoutEffect(() => {
    if (sheet || !ref.current) return
    const { offsetWidth: w, offsetHeight: h } = ref.current
    const r = menu.anchor
    const left = menu.kind === 'mention' ? Math.min(Math.max(8, r.left), window.innerWidth - w - 8) : popoverLeft(r, w, boundsFor(r))
    let top = r.bottom + 6
    let up = false
    if (top + h > window.innerHeight - 8 && r.top - h - 6 > 8) {
      top = r.top - h - 6
      up = true
    }
    // A menu above its anchor hangs from the anchor by its bottom edge, so it stays next to the caret as a filter shortens it.
    setPos({ left, top: Math.max(8, Math.min(top, window.innerHeight - h - 8)), bottom: window.innerHeight - r.top + 6, up })
  }, [menu.anchor, sheet, !!footer])

  useEffect(() => {
    // A picker takes over the keyboard: a field behind it would keep the keyboard up for the wrong thing.
    if (sheet && document.activeElement instanceof HTMLElement) document.activeElement.blur()
    if (!(sheet && menu.quietSearch)) inputRef.current?.focus({ preventScroll: true })
  }, [])

  // A long list is cut between two rows, never through one.
  const list = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const el = list.current
    if (!el || sheet) return
    el.style.maxHeight = ''
    const max = parseFloat(getComputedStyle(el).maxHeight)
    const bottoms = [...el.querySelectorAll<HTMLElement>('.mi')].map((row) => row.offsetTop + row.offsetHeight)
    const fit = listHeightOnRow(bottoms, max, LIST_PAD_PX)
    if (fit !== undefined) el.style.maxHeight = fit + 'px'
  }, [items.length, sheet])

  useEffect(() => {
    ref.current?.querySelector('.mi.active')?.scrollIntoView({ block: 'nearest' })
  }, [active, menu.q])

  // The menu owns the keyboard while it is open, even when focus sits in the comment box.
  const latest = useRef({ menu, items, active })
  latest.current = { menu, items, active }
  useEffect(() => {
    const onKey = whenTopLayer(isTop, (e: KeyboardEvent) => {
      const { menu: m, items: list, active: a } = latest.current
      const n = list.length
      const foot = ref.current?.querySelector<HTMLElement>('.menu-foot')
      // In the footer the keys are its controls': only Escape stays with the menu.
      if (e.key !== 'Escape' && foot?.contains(e.target as Node)) return
      if (e.key === 'Tab' && foot && !e.shiftKey) {
        e.preventDefault()
        foot.querySelector<HTMLElement>('[data-foot-focus], button')?.focus()
      } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault()
        const next = (a + (e.key === 'ArrowDown' ? 1 : -1) + n) % Math.max(n, 1)
        useMenu.setState((s) => (s.menu ? { menu: { ...s.menu, active: next } } : s))
      } else if (e.key === 'Enter' || (e.key === 'Tab' && m.kind === 'mention') || (e.key === ' ' && m.kind === 'pick' && m.search === false)) {
        if (n) {
          e.preventDefault()
          e.stopPropagation()
          pick(m, list[a]!)
        }
      } else if (goesBack(e, m)) {
        e.preventDefault()
        m.onBack?.()
      } else if (e.key === 'Escape') {
        e.preventDefault()
        e.stopPropagation()
        m.onEscape?.()
        closeMenu()
      } else if (e.key === 'Tab') {
        // The focus goes back to what opened the menu, and the next Tab goes on from there.
        e.preventDefault()
        closeMenu()
      }
      else return
      e.stopImmediatePropagation()
    })
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [isTop])

  // A press outside only closes the menu; the press does nothing else.
  useEffect(() => {
    const onDown = (e: PointerEvent) => {
      const t = e.target as Element
      if (t.closest('.menu')) return
      const keepEditing = menu.kind === 'mention' && t.closest(MENTION_HOSTS)
      closeMenu()
      if (keepEditing) return
      e.preventDefault()
      e.stopImmediatePropagation()
      const swallow = (ev: Event) => {
        ev.preventDefault()
        ev.stopImmediatePropagation()
      }
      const types = ['mousedown', 'mouseup', 'click', 'dblclick']
      types.forEach((type) => document.addEventListener(type, swallow, true))
      setTimeout(() => types.forEach((type) => document.removeEventListener(type, swallow, true)), 600)
    }
    document.addEventListener('pointerdown', onDown, true)
    return () => document.removeEventListener('pointerdown', onDown, true)
  }, [menu.kind])

  // The sheet rides above the keyboard, so it follows the visual viewport.
  useEffect(() => (sheet && ref.current ? trackKeyboard(ref.current) : undefined), [sheet])

  useEffect(() => {
    // The keyboard changes the height only; a changed width is a rotation, and the sheet is stale.
    let width = window.innerWidth
    const onResize = () => {
      // A footer holds a choice in progress: a resize must not end it.
      if (menu.kind === 'mention' || (sheet && window.innerWidth === width) || ref.current?.querySelector('.menu-foot')) return
      width = window.innerWidth
      closeMenu()
    }
    window.addEventListener('resize', onResize)
    return () => window.removeEventListener('resize', onResize)
  }, [menu.kind, sheet])

  let lastGroup: string | undefined
  const cls = ['menu', sheet && 'msheet', menu.kind === 'mention' && 'mmention', pos?.up && 'up'].filter(Boolean).join(' ')
  return createPortal(
    <>
      {sheet && <div className="menu-scrim" />}
      <div
        ref={ref}
        className={cls}
        role="dialog"
        // Typed into from an editor: the caret stays there (ui/layers).
        data-keeps-caret={menu.kind === 'mention' || undefined}
        aria-label={menu.title}
        style={sheet ? undefined : pos?.up ? { left: pos.left, bottom: pos.bottom } : { left: pos?.left ?? -9999, top: pos?.top ?? -9999 }}
      >
        <MenuTitle menu={menu} sheet={sheet} />
        {menu.search !== false && menu.kind !== 'mention' && (
          <div className="menu-search">
            <Icon name="search" size="sm" />
            <input
              ref={inputRef}
              id="menu-q"
              value={menu.q}
              onChange={(e) => setMenuQuery(e.target.value)}
              placeholder={menu.placeholder ?? 'Search…'}
              aria-label={menu.placeholder ?? 'Search'}
              autoComplete="off"
            />
            {menu.shortcut && !sheet && <kbd>{menu.shortcut}</kbd>}
          </div>
        )}
        <div ref={list} className="menu-list" role="listbox" aria-multiselectable={menu.multi || undefined}>
          {items.map((x, k) => {
            const on = live.has(x.id)
            const head = x.group && x.group !== lastGroup ? <div className="menu-g">{x.group}</div> : null
            lastGroup = x.group ?? lastGroup
            return (
              <div key={x.id}>
                {x.divided && <div className="menu-sep" role="separator" />}
                {head}
                <MenuRow item={x} on={on} multi={!!menu.multi} active={k === active && !sheet} showHint={!menu.q} onPick={() => pick(menu, x)} />
              </div>
            )
          })}
          {!items.length && <div className="menu-empty">No matches</div>}
        </div>
        {footer && <div className="menu-foot">{footer}</div>}
      </div>
    </>,
    document.body,
  )
}

/** The way back to the list this one was opened from; else, on a sheet, what the list is of. */
function MenuTitle({ menu: { title, onBack }, sheet }: { menu: OpenMenu; sheet: boolean }) {
  if (onBack)
    return (
      <button className="menu-back" aria-label={`${title}: back`} aria-keyshortcuts="Backspace" onClick={onBack}>
        <Icon name="arrow-left" size="sm" />
        {title}
      </button>
    )
  return sheet ? <div className="msheet-h">{title}</div> : null
}

/** The end of a row: a check, a hint, or the way to the list it opens. */
function RowEnd({ item, checked, showHint }: { item: MenuItem; checked: boolean; showHint: boolean }) {
  if (item.opens) return <Icon name="chevron-right" size="sm" className="mi-next" />
  if (checked) return <Icon name="check" size="sm" className="mi-on" />
  return item.hint && showHint ? <span className="mi-hint">{item.hint}</span> : null
}

const rowClass = (x: MenuItem, active: boolean) =>
  Object.entries({ mi: true, active, dis: x.disabled, two: x.sub, wraps: x.wraps })
    .flatMap(([name, on]) => (on ? name : []))
    .join(' ')

/** One row of a picker: the check or checkbox, the lead, the label, and the hint when nothing is typed. */
export function MenuRow({
  item: x,
  on,
  multi,
  active,
  showHint,
  onPick,
  onHover,
}: {
  item: MenuItem
  on: boolean
  multi: boolean
  active: boolean
  showHint: boolean
  onPick: () => void
  onHover?: () => void
}) {
  return (
    <div
      className={rowClass(x, active)}
      role="option"
      aria-selected={on}
      aria-haspopup={x.opens ? 'listbox' : undefined}
      aria-disabled={x.disabled || undefined}
      data-tip={x.disabled ? x.reason : undefined}
      onPointerMove={onHover}
      onClick={(e) => {
        e.preventDefault()
        onPick()
      }}
    >
      {multi && !x.opens && <span className={'mcheck' + (on ? ' on' : '')}>{on && <Icon name="check" />}</span>}
      {x.lead && <span className="mi-lead">{x.lead}</span>}
      <span className="mi-l">
        {x.label}
        {x.sub && <span className="mi-sub">{x.sub}</span>}
      </span>
      {x.count ? <span className="mi-n">{x.count}</span> : x.note && (multi || !on) && <span className="mi-note">{x.note}</span>}
      <RowEnd item={x} checked={!multi && on} showHint={showHint} />
    </div>
  )
}
