import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { create } from 'zustand'
import { useReplica } from '../replica/store'
import { Icon } from './icons'
import { isMobile } from './state'

export type MenuItem = {
  id: string
  label: string
  lead?: ReactNode
  hint?: string
  group?: string
  create?: boolean
  /** Shown but not pickable. `reason` is its tooltip. */
  disabled?: boolean
  reason?: string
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
  /** Items can change while open (a label was just created). */
  itemsNow?: () => MenuItem[]
}

type OpenMenu = MenuConfig & { anchor: DOMRect; q: string; active: number }

type MenuStore = {
  menu: OpenMenu | null
  lastClosed: { sig: string; at: number } | null
}

export const useMenu = create<MenuStore>(() => ({ menu: null, lastClosed: null }))

const REOPEN_GUARD_MS = 250
/** Where typing `@` opens the mention menu: a press there only closes it, and the caret stays. */
const MENTION_HOSTS = '#comment, .ed-desc'

/** Pressing the opener of a menu that just closed (the press that closed it) must not reopen it. */
export function openMenu(anchor: Element, cfg: MenuConfig) {
  const { lastClosed } = useMenu.getState()
  if (lastClosed && lastClosed.sig === cfg.sig && Date.now() - lastClosed.at < REOPEN_GUARD_MS) return
  const current = cfg.startOnSelected ? cfg.selected()[0] : undefined
  const active = Math.max(0, current === undefined ? 0 : cfg.items.findIndex((x) => x.id === current))
  useMenu.setState({ menu: { ...cfg, anchor: anchor.getBoundingClientRect(), q: '', active } })
}

export function closeMenu() {
  const { menu } = useMenu.getState()
  if (!menu) return
  useMenu.setState({ menu: null, lastClosed: { sig: menu.sig, at: Date.now() } })
  menu.onClose?.()
}

export function setMenuQuery(q: string) {
  useMenu.setState((s) => (s.menu ? { menu: { ...s.menu, q, active: 0 } } : s))
}

export const menuIsOpen = (kind?: MenuConfig['kind']) => {
  const m = useMenu.getState().menu
  return !!m && (!kind || m.kind === kind)
}

function filtered(m: OpenMenu): MenuItem[] {
  const q = m.q.toLowerCase().trim()
  const base = m.itemsNow ? m.itemsNow() : m.items
  const items = base.filter((x) => !q || x.label.toLowerCase().includes(q))
  if (m.onCreate && q && !base.some((x) => x.label.toLowerCase() === q)) {
    items.push({ id: '__create', label: m.createLabel ? m.createLabel(m.q.trim()) : `Create label “${m.q.trim()}”`, lead: <Icon name="plus" size="sm" />, create: true })
  }
  return items
}

function pick(m: OpenMenu, item: MenuItem) {
  if (item.disabled) return
  if (item.create) m.onCreate?.(m.q.trim())
  else m.onPick(item.id)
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

function MenuView({ menu }: { menu: OpenMenu }) {
  const ref = useRef<HTMLDivElement>(null)
  const inputRef = useRef<HTMLInputElement>(null)
  const [pos, setPos] = useState<{ left: number; top: number; up: boolean } | null>(null)
  const sheet = isMobile() && menu.kind !== 'mention'
  const items = filtered(menu)
  const active = Math.min(menu.active, Math.max(0, items.length - 1))
  const live = new Set(menu.selected())

  useLayoutEffect(() => {
    if (sheet || !ref.current) return
    const { offsetWidth: w, offsetHeight: h } = ref.current
    const r = menu.anchor
    const left = Math.min(Math.max(8, r.left), window.innerWidth - w - 8)
    let top = r.bottom + 6
    let up = false
    if (top + h > window.innerHeight - 8 && r.top - h - 6 > 8) {
      top = r.top - h - 6
      up = true
    }
    setPos({ left, top: Math.max(8, Math.min(top, window.innerHeight - h - 8)), up })
  }, [menu.anchor, sheet])

  useEffect(() => {
    if (!isMobile()) inputRef.current?.focus({ preventScroll: true })
  }, [])

  useEffect(() => {
    ref.current?.querySelector('.mi.active')?.scrollIntoView({ block: 'nearest' })
  }, [active, menu.q])

  // The menu owns the keyboard while it is open, even when focus sits in the comment box.
  const latest = useRef({ menu, items, active })
  latest.current = { menu, items, active }
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const { menu: m, items: list, active: a } = latest.current
      const n = list.length
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault()
        const next = (a + (e.key === 'ArrowDown' ? 1 : -1) + n) % Math.max(n, 1)
        useMenu.setState((s) => (s.menu ? { menu: { ...s.menu, active: next } } : s))
      } else if (e.key === 'Enter' || (e.key === 'Tab' && m.kind === 'mention')) {
        if (n) {
          e.preventDefault()
          e.stopPropagation()
          pick(m, list[a]!)
        }
      } else if (e.key === 'Escape') {
        e.preventDefault()
        e.stopPropagation()
        closeMenu()
      } else if (e.key === 'Tab') closeMenu()
      else return
      e.stopImmediatePropagation()
    }
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [])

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

  useEffect(() => {
    const onResize = () => menu.kind !== 'mention' && closeMenu()
    window.addEventListener('resize', onResize)
    return () => window.removeEventListener('resize', onResize)
  }, [menu.kind])

  let lastGroup: string | undefined
  const cls = ['menu', sheet && 'msheet', menu.kind === 'mention' && 'mmention', pos?.up && 'up'].filter(Boolean).join(' ')
  return createPortal(
    <>
      {sheet && <div className="menu-scrim" />}
      <div
        ref={ref}
        className={cls}
        role="dialog"
        aria-label={menu.title}
        style={sheet ? undefined : { left: pos?.left ?? -9999, top: pos?.top ?? -9999 }}
      >
        {sheet && <div className="msheet-h">{menu.title}</div>}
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
        <div className="menu-list" role="listbox" aria-multiselectable={menu.multi || undefined}>
          {items.map((x, k) => {
            const on = live.has(x.id)
            const head = x.group && x.group !== lastGroup ? <div className="menu-g">{x.group}</div> : null
            lastGroup = x.group ?? lastGroup
            return (
              <div key={x.id}>
                {head}
                <div
                  className={'mi' + (k === active && !sheet ? ' active' : '') + (x.disabled ? ' dis' : '')}
                  role="option"
                  aria-selected={on}
                  aria-disabled={x.disabled || undefined}
                  data-tip={x.disabled ? x.reason : undefined}
                  onClick={(e) => {
                    e.preventDefault()
                    pick(menu, x)
                  }}
                >
                  {menu.multi && <span className={'mcheck' + (on ? ' on' : '')}>{on && <Icon name="check" />}</span>}
                  <span className="mi-lead">{x.lead}</span>
                  <span className="mi-l">{x.label}</span>
                  {!menu.multi && on ? (
                    <Icon name="check" size="sm" className="mi-on" />
                  ) : x.hint && !menu.q ? (
                    <span className="mi-hint">{x.hint}</span>
                  ) : null}
                </div>
              </div>
            )
          })}
          {!items.length && <div className="menu-empty">No matches</div>}
        </div>
      </div>
    </>,
    document.body,
  )
}
