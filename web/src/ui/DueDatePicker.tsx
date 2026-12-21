import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { create } from 'zustand'
import { setDueDate } from '../replica/actions'
import { useReplica } from '../replica/store'
import { dueLong, isoDay, monthGrid, monthTitle, openOn } from './dueDate'
import { Icon } from './icons'
import { MENU_OPEN_ATTR, closeMenu } from './menu'
import { boundsFor, popoverLeft } from './place'
import { isMobile } from './state'

const WEEKDAYS = ['Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa', 'Su']
const ARROW_DAYS: Record<string, number> = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 }
const REOPEN_GUARD_MS = 250
const TITLE = 'Due date'

/** A day for something that is not an issue yet, such as the new-issue dialog: the picker reports the choice and writes nothing. */
type Draft = { value: string | null; onChoose: (day: string | null) => void }
type Open = { key: string; anchor: Element; rect: DOMRect; draft?: Draft }
type PickerStore = { open: Open | null; lastClosed: { key: string; at: number } | null }
export const useDuePicker = create<PickerStore>(() => ({ open: null, lastClosed: null }))
const DRAFT_KEY = 'draft'

function openPicker(key: string, anchor: Element, draft?: Draft) {
  const { lastClosed } = useDuePicker.getState()
  // The press that closed it must not reopen it.
  if (lastClosed && lastClosed.key === key && Date.now() - lastClosed.at < REOPEN_GUARD_MS) return
  closeMenu()
  anchor.setAttribute(MENU_OPEN_ATTR, '')
  useDuePicker.setState({ open: { key, anchor, rect: anchor.getBoundingClientRect(), draft } })
}

/** Hangs the date picker of one issue from the control that opened it: the chip on a card or row, or the rail. */
export const openDuePicker = (key: string, anchor: Element) => openPicker(key, anchor)

/** The same picker for a day that is not on an issue yet: `onChoose` gets the day, or null for No due date. */
export const openDayPicker = (anchor: Element, value: string | null, onChoose: (day: string | null) => void) =>
  openPicker(DRAFT_KEY, anchor, { value, onChoose })

export function closeDuePicker() {
  const { open } = useDuePicker.getState()
  if (!open) return
  open.anchor.removeAttribute(MENU_OPEN_ATTR)
  useDuePicker.setState({ open: null, lastClosed: { key: open.key, at: Date.now() } })
  if (open.anchor.isConnected) (open.anchor as HTMLElement).focus?.({ preventScroll: true })
}

/** The one open date picker. Mounted once, near the root. */
export function DuePickerHost() {
  const open = useDuePicker((s) => s.open)
  return open ? <Picker open={open} /> : null
}

function Picker({ open }: { open: Open }) {
  const issueDue = useReplica((s) => s.view.issues[open.key]?.due_date ?? null)
  const due = open.draft ? open.draft.value : issueDue
  const exists = useReplica((s) => !!open.draft || !!s.view.issues[open.key])
  const ref = useRef<HTMLDivElement>(null)
  const sheet = isMobile()
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null)
  const [shown, setShown] = useState(() => openOn(due))
  const today = isoDay(new Date())
  const weeks = monthGrid(shown.year, shown.month)

  useLayoutEffect(() => {
    if (sheet || !ref.current) return
    const w = ref.current.offsetWidth
    const h = ref.current.offsetHeight
    const r = open.rect
    const below = r.bottom + 6
    const top = below + h > window.innerHeight - 8 && r.top - h - 6 > 8 ? r.top - h - 6 : below
    setPos({ left: popoverLeft(r, w, boundsFor(r)), top: Math.max(8, top) })
  }, [open, sheet])

  useEffect(() => {
    if (sheet && document.activeElement instanceof HTMLElement) document.activeElement.blur()
    ref.current?.querySelector<HTMLElement>('[data-day-focus]')?.focus({ preventScroll: true })
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      e.stopPropagation()
      closeDuePicker()
    }
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node
      if (ref.current?.contains(t) || open.anchor.contains(t)) return
      closeDuePicker()
    }
    document.addEventListener('keydown', onKey, true)
    document.addEventListener('pointerdown', onDown, true)
    return () => {
      document.removeEventListener('keydown', onKey, true)
      document.removeEventListener('pointerdown', onDown, true)
    }
  }, [open.anchor, sheet])

  // An issue deleted from elsewhere takes its picker with it.
  useEffect(() => {
    if (!exists) closeDuePicker()
  }, [exists])

  const step = (by: number) => {
    const d = new Date(shown.year, shown.month + by, 1)
    setShown({ year: d.getFullYear(), month: d.getMonth() })
  }
  // Arrow keys walk the days, crossing into the next month when they have to.
  const wanted = useRef<string | null>(null)
  const walk = (e: React.KeyboardEvent, day: string) => {
    const by = ARROW_DAYS[e.key]
    if (by === undefined) return
    e.preventDefault()
    const d = new Date(Number(day.slice(0, 4)), Number(day.slice(5, 7)) - 1, Number(day.slice(8)) + by)
    wanted.current = isoDay(d)
    setShown({ year: d.getFullYear(), month: d.getMonth() })
  }
  useEffect(() => {
    if (!wanted.current) return
    ref.current?.querySelector<HTMLElement>(`[data-day="${wanted.current}"]`)?.focus({ preventScroll: true })
    wanted.current = null
  }, [shown])
  const choose = (day: string | null) => {
    closeDuePicker()
    if (open.draft) open.draft.onChoose(day)
    else void setDueDate(open.key, day)
  }
  // The day to focus first: the due date when it is in view, else today when it is, else the 1st.
  const inView = (d: string) => d.startsWith(`${shown.year}-${String(shown.month + 1).padStart(2, '0')}`)
  const focusDay = due && inView(due) ? due : inView(today) ? today : `${shown.year}-${String(shown.month + 1).padStart(2, '0')}-01`

  return createPortal(
    <>
      {sheet && <div className="menu-scrim" />}
      <div
        ref={ref}
        className={'pop due-pop' + (sheet ? ' pop-sheet' : '')}
        role="dialog"
        aria-label={TITLE}
        style={sheet ? undefined : { left: pos?.left ?? -9999, top: pos?.top ?? -9999 }}
      >
        {sheet && <div className="msheet-h">{TITLE}</div>}
        <div className="due-head">
          <button type="button" className="icon-btn" aria-label="Previous month" onClick={() => step(-1)}>
            <Icon name="chevron-left" size="sm" />
          </button>
          <div className="due-month" aria-live="polite">
            {monthTitle(shown.year, shown.month)}
          </div>
          <button type="button" className="icon-btn" aria-label="Next month" onClick={() => step(1)}>
            <Icon name="chevron-right" size="sm" />
          </button>
        </div>
        <div className="due-grid" role="grid" aria-label={monthTitle(shown.year, shown.month)}>
          <div className="due-wk" role="row">
            {WEEKDAYS.map((d) => (
              <span key={d} role="columnheader">
                {d}
              </span>
            ))}
          </div>
          {weeks.map((week, w) => (
            <div key={w} className="due-week" role="row">
              {week.map((day, i) =>
                day ? (
                  <button
                    key={day}
                    type="button"
                    role="gridcell"
                    className={'due-day' + (day === due ? ' on' : '') + (day === today ? ' today' : '')}
                    aria-selected={day === due}
                    aria-label={dueLong(day)}
                    data-day={day}
                    tabIndex={day === focusDay ? 0 : -1}
                    onKeyDown={(e) => walk(e, day)}
                    data-day-focus={day === focusDay ? '' : undefined}
                    onClick={() => choose(day)}
                  >
                    {Number(day.slice(8))}
                  </button>
                ) : (
                  <span key={i} className="due-pad" role="gridcell" />
                ),
              )}
            </div>
          ))}
        </div>
        <div className="due-foot">
          <button type="button" className="due-today" onClick={() => choose(today)}>
            Today
          </button>
          <button type="button" className="due-clear" disabled={!due} onClick={() => choose(null)}>
            No due date
          </button>
        </div>
      </div>
    </>,
    document.body,
  )
}
