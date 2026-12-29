import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { useLocation } from 'react-router'
import { useReplica } from '../replica/store'
import { issueMenuConfig, type IssueMenuKind } from '../shell/issueMenus'
import { MOVE_ICON, MOVE_LABEL, moveHold } from '../shell/move'
import { Icon } from '../ui/icons'
import { IconMore } from '../ui/icons-more'
import { filterItems, MenuRow, type MenuConfig, type MenuItem } from '../ui/menu'
import { useNow } from '../ui/time'
import { useEscapeLayer } from '../ui/useEscape'
import '../styles/ctxmenu.css'
import { copyKey, copyLink, deleteFromList } from './actions'
import { stepActive } from './nav'
import { headingForSubmenu, type Box, type Point, type Side } from './safeTriangle'
import {
  closeCtx,
  closeSub,
  openSub,
  setActive,
  setSubActive,
  setSubInside,
  setSubQuery,
  useCtx,
  type CtxOpen,
  type CtxSub,
} from './store'
import { installContextTriggers } from './triggers'

const EDGE_PX = 8
const SUBMENU_GAP_PX = -4
/** Hover opens a submenu after a beat, so a pointer crossing the menu does not flicker it. */
const HOVER_OPEN_MS = 90
/** A switch to another submenu waits this long while the pointer is heading for the open one. */
const HEADING_SWITCH_MS = 140
const SWALLOW_MS = 600

type CtxRow =
  | { id: string; label: string; lead: ReactNode; kind: IssueMenuKind; run?: undefined }
  | { id: string; label: string; lead: ReactNode; run: (key: string) => void; kind?: undefined }

const ROWS: CtxRow[][] = [
  [
    { id: 'status', label: 'Status', lead: <Icon name="circle-dot" />, kind: 'status' },
    { id: 'assignee', label: 'Assignee', lead: <Icon name="user-round" />, kind: 'assignee' },
    { id: 'labels', label: 'Labels', lead: <Icon name="tag" />, kind: 'labels' },
    { id: 'epic', label: 'Epic', lead: <Icon name="layers" />, kind: 'epic' },
    { id: 'complexity', label: 'Complexity', lead: <Icon name="gauge" />, kind: 'complexity' },
    { id: 'parent', label: 'Make sub-issue of…', lead: <IconMore name="corner-down-right" />, kind: 'parent' },
    { id: 'project', label: MOVE_LABEL, lead: <Icon name={MOVE_ICON} />, kind: 'project' },
  ],
  [
    { id: 'link', label: 'Copy link', lead: <Icon name="link" />, run: (k) => void copyLink(k) },
    { id: 'key', label: 'Copy key', lead: <IconMore name="hash" />, run: (k) => void copyKey(k) },
  ],
  [{ id: 'delete', label: 'Delete issue', lead: <Icon name="trash-2" />, run: (k) => deleteFromList(k) }],
]
const FLAT = ROWS.flat()

/** Why the issue's row cannot be picked right now, or null. */
const blockedBy = (row: CtxRow, key: string) => (row.kind === 'project' ? moveHold(useReplica.getState().view, key, Date.now()) : null)
/** The submenu a row opens for the issue: none while the row is blocked. */
const submenuOf = (row: CtxRow, key: string) => (blockedBy(row, key) ? undefined : row.kind)
/** The row the keyboard goes to next, passing over the blocked ones as a submenu passes over its disabled ones. */
const stepRow = (from: number, dir: 1 | -1, key: string) => stepActive(FLAT.map((row) => ({ disabled: !!blockedBy(row, key) })), from, dir)

/** The context menu of an issue row or card. Mounted once in the shell; owns its triggers. */
export function ContextMenuHost() {
  const open = useCtx((s) => s.open)
  const { pathname } = useLocation()
  useEffect(() => installContextTriggers(), [])
  useEffect(() => closeCtx(), [pathname])
  // Gone issue (deleted from elsewhere, or by this menu): nothing to act on.
  const exists = useReplica((s) => !open || !!s.view.issues[open.key])
  useEffect(() => {
    if (!exists) closeCtx()
  }, [exists])
  if (!open || !exists) return null
  return <ContextMenuView open={open} />
}

function run(row: CtxRow, key: string) {
  if (row.run) {
    closeCtx()
    row.run(key)
  }
}

function ContextMenuView({ open }: { open: CtxOpen }) {
  const active = useCtx((s) => s.active)
  const sub = useCtx((s) => s.sub)
  const rootRef = useRef<HTMLDivElement>(null)
  const subRef = useRef<HTMLDivElement>(null)
  const [pos, setPos] = useState<{ left: number; top: number; origin: string } | null>(null)
  const [subPos, setSubPos] = useState<{ left: number; top: number; side: Side } | null>(null)
  const sheet = open.sheet
  const hover = useRef<{ timer: number; prev: Point | null }>({ timer: 0, prev: null })
  const title = useReplica((s) => s.view.issues[open.key]?.title)
  const now = useNow()
  const hold = useReplica((s) => moveHold(s.view, open.key, now))
  // A claim that lands while the project list is open takes the list away.
  useEffect(() => {
    if (hold && useCtx.getState().sub?.kind === 'project') closeSub()
  }, [hold, sub?.kind])

  useLayoutEffect(() => {
    if (sheet || !rootRef.current) return
    const { offsetWidth: w, offsetHeight: h } = rootRef.current
    let left = open.x
    let top = open.y
    if (left + w > window.innerWidth - EDGE_PX) left = open.x - w
    if (top + h > window.innerHeight - EDGE_PX) top = open.y - h
    left = Math.max(EDGE_PX, left)
    top = Math.max(EDGE_PX, top)
    setPos({ left, top, origin: `${open.x - left}px ${open.y - top}px` })
  }, [open.x, open.y, sheet])

  // The submenu hangs from its row, on the side with room.
  const subKind = sub?.kind
  useLayoutEffect(() => {
    if (sheet || !subKind || !rootRef.current || !subRef.current) return setSubPos(null)
    const root = rootRef.current.getBoundingClientRect()
    const row = rootRef.current.querySelector(`[data-row="${subKind}"]`)?.getBoundingClientRect()
    const { offsetWidth: w, offsetHeight: h } = subRef.current
    const fitsRight = root.right + SUBMENU_GAP_PX + w <= window.innerWidth - EDGE_PX
    const left = fitsRight ? root.right + SUBMENU_GAP_PX : root.left - w - SUBMENU_GAP_PX
    const wanted = (row?.top ?? root.top) - 5
    const top = Math.max(EDGE_PX, Math.min(wanted, window.innerHeight - h - EDGE_PX))
    setSubPos({ left, top, side: fitsRight ? 'right' : 'left' })
  }, [subKind, sheet, pos])

  // A press outside closes the menu and nothing else; the click that follows goes nowhere.
  useEffect(() => {
    const onDown = (e: PointerEvent) => {
      const t = e.target as Element
      if (t.closest('.ctx')) return
      closeCtx()
      // A right click elsewhere reopens the menu on that row; it must reach contextmenu.
      if (e.button === 2) return
      e.preventDefault()
      e.stopImmediatePropagation()
      const swallow = (ev: Event) => {
        ev.preventDefault()
        ev.stopImmediatePropagation()
      }
      const types = ['mousedown', 'mouseup', 'click', 'dblclick']
      types.forEach((type) => document.addEventListener(type, swallow, true))
      setTimeout(() => types.forEach((type) => document.removeEventListener(type, swallow, true)), SWALLOW_MS)
    }
    const onResize = () => closeCtx()
    document.addEventListener('pointerdown', onDown, true)
    window.addEventListener('resize', onResize)
    window.addEventListener('blur', onResize)
    return () => {
      document.removeEventListener('pointerdown', onDown, true)
      window.removeEventListener('resize', onResize)
      window.removeEventListener('blur', onResize)
      clearTimeout(hover.current.timer)
    }
  }, [])

  // The menu owns the keyboard while it is open: no list shortcut fires behind it.
  const isTop = useEscapeLayer()
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || !isTop()) return
      const st = useCtx.getState()
      const s = st.sub
      const stop = () => e.stopImmediatePropagation()
      const inField = (e.target as Element).closest?.('.ctx-q')
      if (e.key === 'Tab') {
        // The focus goes back to what the menu was opened from, and the next Tab goes on from there.
        e.preventDefault()
        stop()
        closeCtx()
        return
      }
      if (e.key === 'Escape') {
        e.preventDefault()
        stop()
        if (s && (s.inside || sheet)) closeSub()
        else closeCtx()
        return
      }
      if (s?.inside) {
        const cfg = issueMenuConfig(s.kind, open.key)
        const items = cfg ? filterItems(cfg, s.q) : []
        if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
          e.preventDefault()
          stop()
          setSubActive(stepActive(items, s.active, e.key === 'ArrowDown' ? 1 : -1))
        } else if (e.key === 'Enter') {
          e.preventDefault()
          stop()
          const item = items[s.active]
          if (cfg && item) pickIn(cfg, s, item)
        } else if (e.key === 'ArrowLeft') {
          const input = e.target as HTMLInputElement
          if (inField && (input.selectionStart ?? 0) > 0) return
          e.preventDefault()
          stop()
          closeSub()
        } else if (e.key === 'ArrowRight' || e.key === 'Home' || e.key === 'End') {
          // Caret movement inside the filter.
          if (inField) return
          stop()
        } else if (e.key === 'Backspace' || e.key.length === 1) {
          // Typing goes to the filter, wherever the focus is.
          if (!inField) document.querySelector<HTMLInputElement>('.ctx-q')?.focus({ preventScroll: true })
          stop()
        } else stop()
        return
      }
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault()
        stop()
        const next = stepRow(st.active, e.key === 'ArrowDown' ? 1 : -1, open.key)
        setActive(next)
        const row = FLAT[next]
        // An open submenu follows the highlighted row.
        const kind = row && submenuOf(row, open.key)
        if (s && kind) openSub(kind, false)
        else if (s) closeSub()
      } else if (e.key === 'ArrowRight' || e.key === 'Enter') {
        const row = FLAT[st.active]
        e.preventDefault()
        stop()
        if (!row) return
        const kind = submenuOf(row, open.key)
        if (kind) openFrom(kind, open.key)
        else if (e.key === 'Enter') run(row, open.key)
      } else if (e.key === 'ArrowLeft') {
        e.preventDefault()
        stop()
        closeSub()
      } else stop()
    }
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [open.key, sheet, isTop])

  const cancelHover = () => clearTimeout(hover.current.timer)

  const onRowEnter = (row: CtxRow, index: number, e: React.PointerEvent) => {
    if (e.pointerType === 'touch') return
    setActive(index)
    cancelHover()
    const s = useCtx.getState().sub
    const target = submenuOf(row, open.key)
    if (s?.kind === target) return
    const box = subRef.current?.getBoundingClientRect()
    const heading = !!(s && box && subPos && headingForSubmenu(hover.current.prev, { x: e.clientX, y: e.clientY }, box as Box, subPos.side))
    const apply = () => (target ? openSub(target, false) : closeSub())
    if (!s) {
      if (target) hover.current.timer = window.setTimeout(apply, HOVER_OPEN_MS)
    } else if (heading) hover.current.timer = window.setTimeout(apply, HEADING_SWITCH_MS)
    else apply()
  }

  const rootClass = ['menu', 'ctx', sheet && 'msheet', sheet && sub && 'ctx-hidden'].filter(Boolean).join(' ')
  const showSub = !!sub && !!issueMenuConfig(sub.kind, open.key)
  let index = -1
  return createPortal(
    <>
      {sheet && <div className="menu-scrim" onClick={closeCtx} />}
      <div
        ref={rootRef}
        className={rootClass}
        role="menu"
        aria-label={`${open.key} actions`}
        style={sheet ? undefined : { left: pos?.left ?? -9999, top: pos?.top ?? -9999, transformOrigin: pos?.origin }}
        onPointerMove={(e) => {
          hover.current.prev = { x: e.clientX, y: e.clientY }
        }}
        onContextMenu={(e) => e.preventDefault()}
      >
        {sheet && (
          <div className="msheet-h ctx-h">
            <span className="ctx-h-k">{open.key}</span>
            <span className="ctx-h-t">{title}</span>
          </div>
        )}
        <div className="menu-list ctx-list">
          {ROWS.map((group, g) => (
            <div key={g} className="ctx-group">
              {group.map((row) => {
                const i = ++index
                const on = i === active && !sheet && !sub?.inside
                const blocked = row.kind === 'project' ? hold : null
                const submenu = !!row.kind && !blocked
                const opened = submenu && sub?.kind === row.kind
                return (
                  <div
                    key={row.id}
                    data-row={row.id}
                    role="menuitem"
                    aria-disabled={blocked ? true : undefined}
                    data-tip={blocked ?? undefined}
                    aria-haspopup={submenu || undefined}
                    aria-expanded={submenu ? !!opened : undefined}
                    className={'mi' + (on ? ' active' : '') + (opened ? ' open' : '') + (blocked ? ' dis' : '')}
                    onPointerEnter={(e) => onRowEnter(row, i, e)}
                    onClick={(e) => {
                      e.preventDefault()
                      const kind = submenuOf(row, open.key)
                      if (kind) openFrom(kind, open.key)
                      else run(row, open.key)
                    }}
                  >
                    <span className="mi-lead">{row.lead}</span>
                    <span className="mi-l">{row.label}</span>
                    {!sheet && submenu && <span className="mi-hint">{issueMenuConfig(row.kind!, open.key)?.shortcut}</span>}
                    {/* A finger has no tooltip: the sheet says why in the row. */}
                    {sheet && blocked && <span className="mi-note">{blocked}</span>}
                    {submenu && <Icon name="chevron-right" size="sm" className="ctx-chev" />}
                  </div>
                )
              })}
            </div>
          ))}
        </div>
      </div>
      {showSub && sub && (
        <SubMenu
          open={open}
          sub={sub}
          sheet={sheet}
          boxRef={subRef}
          pos={subPos}
          onEnter={() => {
            cancelHover()
            if (!sheet) setSubInside(true)
          }}
        />
      )}
    </>,
    document.body,
  )
}

/** Open a submenu for the keyboard (focus goes in) or the pointer; on a sheet it replaces the list. */
function openFrom(kind: IssueMenuKind, key: string) {
  const cfg = issueMenuConfig(kind, key)
  if (!cfg) return
  const items = filterItems(cfg, '')
  const selected = new Set(cfg.selected())
  const at = cfg.multi ? 0 : items.findIndex((x) => selected.has(x.id))
  openSub(kind, true, Math.max(0, stepActive(items, Math.max(at, 0) - 1, 1)))
}

function pickIn(cfg: MenuConfig, sub: CtxSub, item: MenuItem) {
  if (item.disabled) return
  if (item.create) cfg.onCreate?.(sub.q.trim())
  else cfg.onPick(item.id)
  if (cfg.multi) setSubQuery('')
  else closeCtx()
}

function SubMenu({
  open,
  sub,
  sheet,
  boxRef,
  pos,
  onEnter,
}: {
  open: CtxOpen
  sub: CtxSub
  sheet: boolean
  boxRef: React.RefObject<HTMLDivElement | null>
  pos: { left: number; top: number; side: Side } | null
  onEnter: () => void
}) {
  // The check marks follow the replica, so a pick shows at once.
  useReplica((s) => s.view)
  const inputRef = useRef<HTMLInputElement>(null)
  const cfg = issueMenuConfig(sub.kind, open.key)
  const items = cfg ? filterItems(cfg, sub.q) : []
  const active = sub.active
  const selected = new Set(cfg?.selected() ?? [])
  const touch = open.origin === 'touch'

  useEffect(() => {
    const input = inputRef.current
    if (!input) return
    if (sub.inside && !(touch && sheet)) input.focus({ preventScroll: true })
    else if (!sub.inside) input.blur()
  }, [sub.inside, sub.kind, touch, sheet])

  useEffect(() => {
    boxRef.current?.querySelector('.mi.active')?.scrollIntoView({ block: 'nearest' })
  }, [active, sub.q, boxRef])

  if (!cfg) return null
  let lastGroup: string | undefined
  return (
    <div
      ref={boxRef}
      className={['menu', 'ctx', 'ctx-sub', sheet ? 'msheet' : pos?.side === 'left' ? 'to-left' : ''].filter(Boolean).join(' ')}
      role="menu"
      aria-label={cfg.title}
      style={sheet ? undefined : { left: pos?.left ?? -9999, top: pos?.top ?? -9999 }}
      onPointerEnter={onEnter}
      onContextMenu={(e) => e.preventDefault()}
    >
      {sheet && (
        <div className="msheet-h ctx-back">
          <button className="ctx-back-b" onClick={closeSub} aria-label="Back">
            <Icon name="arrow-left" />
          </button>
          <span>{cfg.title}</span>
        </div>
      )}
      <div className="menu-search">
        <Icon name="search" size="sm" />
        <input
          ref={inputRef}
          className="ctx-q"
          value={sub.q}
          onChange={(e) => setSubQuery(e.target.value)}
          onFocus={() => !sub.inside && setSubInside(true)}
          placeholder={cfg.placeholder ?? 'Search…'}
          aria-label={cfg.placeholder ?? 'Search'}
          autoComplete="off"
        />
      </div>
      <div className="menu-list" role="listbox" aria-multiselectable={cfg.multi || undefined}>
        {items.map((x, k) => {
          const head = x.group && x.group !== lastGroup ? <div className="menu-g">{x.group}</div> : null
          lastGroup = x.group ?? lastGroup
          return (
            <div key={x.id}>
              {x.divided && <div className="menu-sep" role="separator" />}
              {head}
              <MenuRow
                item={x}
                on={selected.has(x.id)}
                multi={!!cfg.multi}
                active={k === active && !sheet}
                showHint={!sub.q}
                onHover={() => !sheet && k !== active && setSubActive(k)}
                onPick={() => pickIn(cfg, sub, x)}
              />
            </div>
          )
        })}
        {!items.length && <div className="menu-empty">No matches</div>}
      </div>
    </div>
  )
}
