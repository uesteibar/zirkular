import { useEffect } from 'react'
import { flushSync } from 'react-dom'
import { moveIssue } from '../../replica/actions'
import { planMove, staysInProject } from '../../replica/move'
import { dropRefusal } from '../../replica/ownership'
import { useSession } from '../../session'
import type { Status } from '../../replica/types'
import { useReplica } from '../../replica/store'
import { showToast } from '../../ui/toast'
import { dropOnto, neighborsAt } from './dropTarget'

/**
 * Drag and drop for board cards and list rows, on pointer events: mouse, and
 * touch after a long press. The drag layer works on the DOM directly (a ghost
 * that follows the pointer, a dashed gap that slides between cards) and hands
 * the drop to the store, so React renders the result and the card stays where
 * it was dropped. Escape and a cancelled pointer put everything back.
 */

const ITEM = '.kcard, .lrows > .row'
const CELLS = '.kcell, .lrows'
const FLIP_ITEMS = '.kcard, .row, .group-h, .lane-h'
const CLS = { placeholder: 'placeholder', source: 'drag-src', ghost: 'drag-ghost', hint: 'drag-hint', over: 'over', refused: 'nodrop', dragging: 'dragging', panning: 'panning' }

const LONG_PRESS_MS = 260
const MOUSE_SLOP_PX = 4
const TOUCH_SLOP_PX = 8
const EDGE_PX = 56
const SCROLL_X_PX = 9
const SCROLL_Y_PX = 8
const CLICK_GUARD_MS = 60
const FLIP_MS = 200
const FLY_MS = 260
const EASE = 'cubic-bezier(.22,1,.36,1)'
const VIBRATE_MS = 8
const CARD_TILT_DEG = 1.5

type Kind = 'card' | 'row'

type Drag = {
  item: HTMLElement
  kind: Kind
  key: string
  x0: number
  y0: number
  x: number
  y: number
  touch: boolean
  active: boolean
  timer?: ReturnType<typeof setTimeout>
  raf?: number
  rect?: DOMRect
  scroller?: HTMLElement
  ghost?: HTMLElement
  gap?: HTMLElement
  cell?: HTMLElement
  /** Why the cell under the pointer refuses this card (empty: it refuses without words); the ghost says it and a drop there repeats it. */
  refusal?: string
}

type Pan = { board: HTMLElement; x: number; y: number; left: number; top: number; moved: boolean }

const all = <T extends Element>(selector: string, root: ParentNode = document) => [...root.querySelectorAll<T>(selector)]
const isCollapsed = (cell: Element) => cell.classList.contains('kcell-done') || cell.classList.contains('collapsed')

/** The card waits out of the way while its copy is dragged. React never sets `style` on it, so this is safe. */
const hide = (el: HTMLElement) => {
  el.classList.add(CLS.source)
  el.style.display = 'none'
}
const unhide = (el: HTMLElement) => {
  el.classList.remove(CLS.source)
  el.style.display = ''
}

/** A copy that is not an issue any more: it has no key, so nothing finds it by key. */
function clone(item: HTMLElement) {
  const copy = item.cloneNode(true) as HTMLElement
  copy.removeAttribute('data-key')
  copy.setAttribute('aria-hidden', 'true')
  return copy
}

/**
 * Why the store refuses this issue the cell (an agent's issue only goes to Backlog, or from Backlog to Todo; a project's lane takes only its
 * own issues, and says nothing about it); null when it accepts.
 */
function refusal(key: string, cell: HTMLElement): string | null {
  const view = useReplica.getState().view
  const issue = view.issues[key]
  if (!issue) return null
  if (!staysInProject(issue, cell.dataset.project)) return ''
  const me = useSession.getState().member?.id ?? ''
  return dropRefusal(view, issue, me, cell.dataset.status as Status)
}

/** The hint rides on the ghost, in the muted style of the card meta. */
function showHint(ghost: HTMLElement, text: string | undefined) {
  let hint = ghost.querySelector<HTMLElement>('.' + CLS.hint)
  if (!text) return hint?.remove()
  if (!hint) {
    hint = document.createElement('div')
    hint.className = CLS.hint
    ghost.appendChild(hint)
  }
  hint.textContent = text
}

export function installDragAndDrop(): () => void {
  let drag: Drag | null = null
  let pan: Pan | null = null
  let suppressClick = false
  // Escape ends the drag while the button is still down: the release that follows must not click.
  let cancelledByKey = false

  const guardClick = () => {
    suppressClick = true
    setTimeout(() => (suppressClick = false), CLICK_GUARD_MS)
  }

  /** FLIP: run a DOM change, then slide what moved from its old place to its new one. */
  const flip = (change: () => void) => {
    const root = drag?.scroller ?? document.body
    const els = all<HTMLElement>(FLIP_ITEMS, root).filter(
      (el) => !el.classList.contains(CLS.source) && !el.classList.contains(CLS.ghost) && !el.classList.contains(CLS.placeholder),
    )
    const before = new Map(els.map((el) => [el, el.getBoundingClientRect()]))
    change()
    for (const el of els) {
      const a = before.get(el)
      if (!el.isConnected || !a) continue
      el.getAnimations().forEach((x) => x.cancel())
      const b = el.getBoundingClientRect()
      const dx = a.left - b.left
      const dy = a.top - b.top
      if (Math.abs(dx) < 1 && Math.abs(dy) < 1) continue
      el.animate([{ transform: `translate(${dx}px, ${dy}px)` }, { transform: 'none' }], { duration: FLIP_MS, easing: EASE })
    }
  }

  const start = () => {
    const d = drag!
    const r = d.item.getBoundingClientRect()
    d.rect = r
    d.scroller = (d.item.closest('#board') ?? d.item.closest('.content')) as HTMLElement
    d.ghost = clone(d.item)
    d.ghost.classList.add(CLS.ghost)
    Object.assign(d.ghost.style, { left: r.left + 'px', top: r.top + 'px', width: r.width + 'px' })
    document.body.appendChild(d.ghost)
    // The gap is a copy that holds the card's place; the card itself waits out of the way.
    d.gap = clone(d.item)
    d.gap.classList.add(CLS.placeholder)
    d.gap.style.height = r.height + 'px'
    d.item.before(d.gap)
    hide(d.item)
    d.active = true
    flip(() => document.body.classList.add(CLS.dragging))
    if (d.touch) navigator.vibrate?.(VIBRATE_MS)
    move()
    const tick = () => {
      if (!drag?.active) return
      const b = d.scroller
      if (b) {
        const br = b.getBoundingClientRect()
        const sx = drag.x < br.left + EDGE_PX ? -1 : drag.x > br.right - EDGE_PX ? 1 : 0
        const sy = drag.y < br.top + EDGE_PX ? -1 : drag.y > br.bottom - EDGE_PX ? 1 : 0
        if (sx || sy) {
          b.scrollLeft += sx * SCROLL_X_PX
          b.scrollTop += sy * SCROLL_Y_PX
          hover()
        }
      }
      drag.raf = requestAnimationFrame(tick)
    }
    d.raf = requestAnimationFrame(tick)
  }

  /** Slide the gap to where the pointer is. A pointer over nothing leaves it where it was. */
  const hover = () => {
    const d = drag!
    const under = document.elementFromPoint(d.x, d.y)
    let cell = (under?.closest(CELLS) ?? under?.closest('.lgroup')?.querySelector('.lrows') ?? null) as HTMLElement | null
    if (cell && (!d.scroller!.contains(cell) || (d.kind === 'card') !== cell.classList.contains('kcell'))) cell = null
    all(CELLS + '.' + CLS.over).forEach((c) => c !== cell && c.classList.remove(CLS.over))
    all(CELLS + '.' + CLS.refused).forEach((c) => c !== cell && c.classList.remove(CLS.refused))
    d.refusal = cell ? (refusal(d.key, cell) ?? undefined) : undefined
    showHint(d.ghost!, d.refusal)
    if (!cell) return
    const gap = d.gap!
    if (d.refusal !== undefined) {
      // Not allowed here: no live gap, the card's place stays where it began, and a drop goes back.
      cell.classList.add(CLS.refused)
      d.cell = undefined
      if (gap.nextElementSibling !== d.item) flip(() => d.item.before(gap))
      return
    }
    cell.classList.add(CLS.over)
    d.cell = cell
    if (isCollapsed(cell)) {
      // Dropping on a collapsed Done: no gap, the card just goes there.
      if (gap.isConnected) flip(() => gap.remove())
      return
    }
    const top = cell.getBoundingClientRect().top
    const siblings = [...cell.children].filter(
      (c): c is HTMLElement => c !== gap && c instanceof HTMLElement && !c.classList.contains(CLS.source),
    )
    // The gap goes before the first card whose middle is below the pointer.
    const next = siblings.find((c) => d.y < top + c.offsetTop + c.offsetHeight / 2) ?? null
    if (gap.parentElement === cell && gap.nextElementSibling === next) return
    flip(() => cell.insertBefore(gap, next))
  }

  const move = () => {
    const d = drag!
    const tilt = d.kind === 'card' ? CARD_TILT_DEG : 0
    d.ghost!.style.transform = `translate(${d.x - d.x0}px, ${d.y - d.y0}px) rotate(${tilt}deg)`
    hover()
  }

  const fly = (ghost: HTMLElement, from: DOMRect, target: Element, fade = false) => {
    const to = target.getBoundingClientRect()
    ghost.style.transition = `transform ${FLY_MS}ms ${EASE}, opacity ${FLY_MS}ms, box-shadow 240ms`
    ghost.style.boxShadow = '0 1px 1px rgba(24,24,27,.03)'
    ghost.style.transform = `translate(${to.left - from.left}px, ${to.top - from.top}px)${fade ? ' scale(.6)' : ''}`
    if (fade) ghost.style.opacity = '0'
  }

  const finish = (commit: boolean) => {
    const d = drag!
    const ghost = d.ghost!
    const gap = d.gap!
    const from = d.rect!
    cancelAnimationFrame(d.raf!)
    all(CELLS + '.' + CLS.over).forEach((c) => c.classList.remove(CLS.over))
    all(CELLS + '.' + CLS.refused).forEach((c) => c.classList.remove(CLS.refused))

    const restore = () => {
      flip(() => {
        gap.remove()
        unhide(d.item)
        document.body.classList.remove(CLS.dragging)
      })
      fly(ghost, from, d.item)
      setTimeout(() => ghost.remove(), FLY_MS)
    }
    const cell = d.cell
    if (commit && d.refusal) showToast(d.refusal, 'x')
    if (!commit || !cell || refusal(d.key, cell) !== null) return restore()

    const collapsed = isCollapsed(cell)
    const keys = collapsed
      ? []
      : [...cell.children].filter((c) => c !== gap && !c.classList.contains(CLS.source)).map((c) => (c as HTMLElement).dataset.key ?? '')
    const index = collapsed ? 0 : [...cell.children].filter((c) => !c.classList.contains(CLS.source)).indexOf(gap)
    const view = useReplica.getState().view
    const project = view.issues[d.key]?.project_id
    const at = neighborsAt(keys, Math.max(0, index), (k) => !!k && view.issues[k]?.project_id === project)
    const drop = dropOnto(cell.dataset, at)

    if (!planMove(view, d.key, drop)) return restore()
    flip(() => {
      unhide(d.item)
      gap.remove()
      document.body.classList.remove(CLS.dragging)
      // The store shows the drop at once; React renders it before the next line.
      flushSync(() => void moveIssue(d.key, drop))
    })
    if (collapsed) {
      const sum = d.kind === 'card' ? cell : cell.closest('.lgroup')?.querySelector('.group-h')
      if (sum) fly(ghost, from, sum, true)
      else ghost.style.opacity = '0'
      setTimeout(() => {
        ghost.remove()
        const s = d.kind === 'card' ? cell.querySelector('.done-sum') : cell.closest('.lgroup')?.querySelector('.group-h')
        s?.classList.add('kflash')
      }, FLY_MS)
      showToast(`${d.key} moved to Done`)
      return
    }
    const target = document.querySelector<HTMLElement>(`.kcard[data-key="${d.key}"], .lrows > .row[data-key="${d.key}"]`)
    if (!target) return ghost.remove()
    target.classList.add(CLS.placeholder)
    target.scrollIntoView({ block: 'nearest', inline: 'nearest' })
    fly(ghost, from, target)
    setTimeout(() => {
      ghost.remove()
      target.classList.remove(CLS.placeholder)
    }, FLY_MS)
  }

  const end = (commit: boolean) => {
    const d = drag
    if (!d) return
    clearTimeout(d.timer)
    if (d.active) {
      guardClick()
      finish(commit)
    }
    drag = null
  }

  const onDown = (e: PointerEvent) => {
    const t = e.target as Element
    const item = t.closest<HTMLElement>(ITEM)
    if (item && !t.closest('button, a') && !(e.pointerType === 'mouse' && e.button !== 0)) {
      drag = {
        item,
        kind: item.classList.contains('kcard') ? 'card' : 'row',
        key: item.dataset.key ?? '',
        x0: e.clientX,
        y0: e.clientY,
        x: e.clientX,
        y: e.clientY,
        touch: e.pointerType === 'touch',
        active: false,
      }
      if (drag.touch)
        drag.timer = setTimeout(() => {
          if (drag && !drag.active) start()
        }, LONG_PRESS_MS)
      return
    }
    const board = t.closest<HTMLElement>('#board')
    if (board && e.pointerType === 'mouse' && e.button === 0 && !t.closest('.kcard, button, a')) {
      pan = { board, x: e.clientX, y: e.clientY, left: board.scrollLeft, top: board.scrollTop, moved: false }
    }
  }
  const onMove = (e: PointerEvent) => {
    if (pan) {
      const dx = e.clientX - pan.x
      const dy = e.clientY - pan.y
      if (!pan.moved && Math.hypot(dx, dy) > MOUSE_SLOP_PX) {
        pan.moved = true
        document.body.classList.add(CLS.panning)
      }
      if (pan.moved) {
        pan.board.scrollLeft = pan.left - dx
        pan.board.scrollTop = pan.top - dy
      }
      return
    }
    if (!drag) return
    drag.x = e.clientX
    drag.y = e.clientY
    if (!drag.active) {
      const dist = Math.hypot(drag.x - drag.x0, drag.y - drag.y0)
      if (drag.touch) {
        // Moving before the long press is a scroll, not a drag.
        if (dist > TOUCH_SLOP_PX) {
          clearTimeout(drag.timer)
          drag = null
        }
      } else if (dist > MOUSE_SLOP_PX) start()
      return
    }
    move()
  }
  const endPan = () => {
    if (pan?.moved) guardClick()
    document.body.classList.remove(CLS.panning)
    pan = null
  }
  const onUp = () => {
    if (cancelledByKey) {
      cancelledByKey = false
      guardClick()
    }
    if (pan) endPan()
    end(true)
  }
  const onCancel = () => {
    endPan()
    end(false)
  }
  const onKey = (e: KeyboardEvent) => {
    if (e.key !== 'Escape' || !drag?.active) return
    e.preventDefault()
    e.stopImmediatePropagation()
    cancelledByKey = true
    end(false)
  }
  const onTouchMove = (e: TouchEvent) => {
    if (drag?.active) e.preventDefault()
  }
  const onContext = (e: Event) => {
    if ((e.target as Element).closest?.(ITEM)) e.preventDefault()
  }
  const onClick = (e: Event) => {
    if (!suppressClick) return
    e.preventDefault()
    e.stopPropagation()
    suppressClick = false
  }

  document.addEventListener('pointerdown', onDown)
  document.addEventListener('pointermove', onMove)
  document.addEventListener('pointerup', onUp)
  document.addEventListener('pointercancel', onCancel)
  document.addEventListener('keydown', onKey, true)
  document.addEventListener('touchmove', onTouchMove, { passive: false })
  document.addEventListener('contextmenu', onContext)
  document.addEventListener('click', onClick, true)
  return () => {
    document.removeEventListener('pointerdown', onDown)
    document.removeEventListener('pointermove', onMove)
    document.removeEventListener('pointerup', onUp)
    document.removeEventListener('pointercancel', onCancel)
    document.removeEventListener('keydown', onKey, true)
    document.removeEventListener('touchmove', onTouchMove)
    document.removeEventListener('contextmenu', onContext)
    document.removeEventListener('click', onClick, true)
  }
}

/** Mounted once, near the root: the listeners are the document's. */
export function useDragAndDrop() {
  useEffect(installDragAndDrop, [])
}
