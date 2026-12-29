import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createPortal, flushSync } from 'react-dom'
import { create } from 'zustand'
import { setDueDate } from '../replica/actions'
import { useReplica } from '../replica/store'
import { dueLong, dueOf, isoDay, localMoment, monthGrid, monthTitle, openOn, type Due } from './dueDate'
import { parseTime, startTime } from './dueTime'
import { Icon } from './icons'
import { MENU_OPEN_ATTR, closeMenu } from './menu'
import { boundsFor, popoverLeft, popoverTop } from './place'
import { isMobile } from './state'
import { useNow } from './time'
import { TimeField } from './TimeField'
import { TimeRuler } from './TimeRuler'
import { trackKeyboard } from './viewport'
import { useEscapeLayer } from './useEscape'

const WEEKDAYS = ['Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa', 'Su']
const ARROW_DAYS: Record<string, number> = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 }
const REOPEN_GUARD_MS = 250
const TITLE = 'Due date'
/** The longest month takes six weeks. */
const MOST_WEEKS = 6

/** A due date for something that is not an issue yet, such as the new-issue dialog: the picker reports the choice and writes nothing. */
type Draft = { value: Due | null; onChoose: (due: Due | null) => void }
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

/** The same picker for a due date that is not on an issue yet: `onChoose` gets it, or null for No due date. */
export const openDayPicker = (anchor: Element, value: Due | null, onChoose: (due: Due | null) => void) =>
  openPicker(DRAFT_KEY, anchor, { value, onChoose })

export function closeDuePicker() {
  const { open } = useDuePicker.getState()
  if (!open) return
  open.anchor.removeAttribute(MENU_OPEN_ATTR)
  useDuePicker.setState({ open: null, lastClosed: { key: open.key, at: Date.now() } })
}

/** The one open date picker. Mounted once, near the root. */
export function DuePickerHost() {
  const open = useDuePicker((s) => s.open)
  return open ? <Picker key={open.key} open={open} /> : null
}

/** The text in the time field while someone types, and the time from before, which comes back when the text is no time. */
type Typing = { text: string; before: string; refused: boolean }

/**
 * Without a time a day is chosen with one press, and that is all. Once the time is touched the choice is kept here
 * until the picker closes, so a throw of the ruler or a corrected time is one write.
 */
function Picker({ open }: { open: Open }) {
  const isTop = useEscapeLayer()
  const issue = useReplica((s) => s.view.issues[open.key])
  const saved = open.draft ? open.draft.value : issue ? dueOf(issue) : null
  const exists = !!open.draft || !!issue
  const [edit, setEdit] = useState<Due | null>(null)
  const due = edit ?? saved
  const time = due?.time ?? null
  const [typing, setTyping] = useState<Typing | null>(null)
  const now = useNow()
  const today = isoDay(new Date(now))
  // The ruler keeps its last place while it folds away.
  const lastTime = useRef(startTime(today))
  if (time) lastTime.current = time
  const ref = useRef<HTMLDivElement>(null)
  const field = useRef<HTMLInputElement>(null)
  const addButton = useRef<HTMLButtonElement>(null)
  const sheet = isMobile()
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null)
  const [shown, setShown] = useState(() => openOn(due?.day ?? null))
  const weeks = monthGrid(shown.year, shown.month)

  // Measured when it opens and when the ruler comes or goes, not for a longer month: the arrows stay under the pointer.
  useLayoutEffect(() => {
    const el = ref.current
    if (sheet || !el) return
    const height = (part: string) => el.querySelector<HTMLElement>(part)!.offsetHeight
    // The fold is still on its way when it opens or closes, so the popover counts with the ruler or without it.
    const closed = el.offsetHeight - height('.ruler-fold')
    const ruler = height('.ruler')
    const longer = (MOST_WEEKS - weeks.length) * height('.due-week')
    const at = closed + (time ? ruler : 0)
    const r = open.rect
    const top = popoverTop(r, { now: at, most: at + longer, full: closed + longer + ruler }, window.innerHeight)
    setPos({ left: popoverLeft(r, el.offsetWidth, boundsFor(r)), top })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, sheet, !time])
  useEffect(() => (sheet && ref.current ? trackKeyboard(ref.current) : undefined), [sheet])

  /** The one way out that writes: every other one leaves the due date as it was. */
  const finish = (to: Due | null) => {
    closeDuePicker()
    if (open.draft) open.draft.onChoose(to)
    else void setDueDate(open.key, to)
  }
  const leave = useRef(() => {})
  leave.current = () => (edit ? finish(edit) : closeDuePicker())

  useEffect(() => {
    if (sheet && document.activeElement instanceof HTMLElement) document.activeElement.blur()
    ref.current?.querySelector<HTMLElement>('[data-day-focus]')?.focus({ preventScroll: true })
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || !isTop()) return
      e.preventDefault()
      e.stopPropagation()
      closeDuePicker()
    }
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node
      if (ref.current?.contains(t) || open.anchor.contains(t)) return
      leave.current()
    }
    document.addEventListener('keydown', onKey, true)
    document.addEventListener('pointerdown', onDown, true)
    return () => {
      document.removeEventListener('keydown', onKey, true)
      document.removeEventListener('pointerdown', onDown, true)
    }
  }, [open.anchor, sheet, isTop])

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
  const setTime = (to: string) => setEdit({ day: due!.day, time: to })
  const onTime = (to: string) => {
    setTyping(null)
    setTime(to)
  }
  const onType = (text: string) => {
    const before = typing?.before ?? time!
    setTyping({ text, before, refused: false })
    setTime(parseTime(text) ?? before)
  }
  const refuse = () => setTyping((t) => (t && !parseTime(t.text) ? { ...t, refused: true } : null))
  // On a phone the field would bring the keyboard over the ruler, so it waits for a tap.
  const focusTime = () => !sheet && field.current?.focus({ preventScroll: true })
  const addTime = () => {
    const day = due?.day ?? today
    flushSync(() => setEdit({ day, time: startTime(day) }))
    focusTime()
  }
  const removeTime = () => {
    setTyping(null)
    flushSync(() => setEdit({ day: due!.day, time: null }))
    addButton.current?.focus({ preventScroll: true })
  }
  const pickDay = (day: string, pressed: boolean) => {
    if (!edit) return finish({ day, time })
    setEdit({ day, time })
    if (pressed) focusTime()
  }
  const done = () => {
    if (!typing || parseTime(typing.text)) return finish(due)
    refuse()
    field.current?.focus({ preventScroll: true })
  }
  // The day to focus first: the due date when it is in view, else today when it is, else the 1st.
  const inView = (d: string) => d.startsWith(`${shown.year}-${String(shown.month + 1).padStart(2, '0')}`)
  const focusDay = due && inView(due.day) ? due.day : inView(today) ? today : `${shown.year}-${String(shown.month + 1).padStart(2, '0')}-01`

  return createPortal(
    <>
      {sheet && <div className="menu-scrim" />}
      <div
        ref={ref}
        className={'pop due-pop' + (sheet ? ' pop-sheet' : '') + (edit ? ' moves' : '')}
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
                    className={'due-day' + (day === due?.day ? ' on' : '') + (day === today ? ' today' : '')}
                    aria-selected={day === due?.day}
                    aria-label={dueLong(day)}
                    data-day={day}
                    tabIndex={day === focusDay ? 0 : -1}
                    onKeyDown={(e) => walk(e, day)}
                    data-day-focus={day === focusDay ? '' : undefined}
                    onClick={(e) => pickDay(day, e.detail > 0)}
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
        <div className="due-when">
          {time ? (
            <>
              <Icon name="clock" />
              <TimeField
                ref={field}
                time={time}
                typed={typing?.text ?? null}
                refused={!!typing?.refused}
                onType={onType}
                onFocus={() => setEdit((e) => e ?? due)}
                onLeave={refuse}
                onTime={onTime}
                onEnter={done}
              />
              <span className="due-past" role="status">
                {localMoment(due!.day, time) <= now && 'already past'}
              </span>
              <button type="button" className="due-unset" aria-label="Remove time" onClick={removeTime}>
                <Icon name="x" />
              </button>
            </>
          ) : (
            <button ref={addButton} type="button" className="due-add" onClick={addTime}>
              <Icon name="clock" />
              Add time
            </button>
          )}
        </div>
        <TimeRuler time={lastTime.current} open={!!time} onTime={onTime} onEnter={done} />
        <div className="due-foot">
          {time || edit ? (
            <>
              <button type="button" className="due-clear" onClick={() => finish(null)}>
                No due date
              </button>
              <button type="button" className="btn primary" onClick={done}>
                Done
              </button>
            </>
          ) : (
            <>
              <button type="button" className="due-today" onClick={() => finish({ day: today, time: null })}>
                Today
              </button>
              <button type="button" className="due-clear" disabled={!due} onClick={() => finish(null)}>
                No due date
              </button>
            </>
          )}
        </div>
      </div>
    </>,
    document.body,
  )
}
