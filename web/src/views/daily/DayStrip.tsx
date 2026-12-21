import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties, type PointerEvent } from 'react'
import { dueLong } from '../../ui/dueDate'
import { Icon } from '../../ui/icons'
import { reducedMotion, usePhone } from '../../ui/state'
import { addDays, dayTitle, glassLevel, longDay, mondayOf, MONTH_LONG, monthOfWeek, shiftMonth, shortDay, type MonthView } from './days'

const WEEKDAYS = ['M', 'T', 'W', 'T', 'F', 'S', 'S']
const WEEKDAY_NAMES = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun']
const EASE = 'cubic-bezier(.22,1,.36,1)'
/** A new week or month comes in from the side it lies on. */
const SLIDE_PX = 36
const SLIDE_MS = 240
/** On a desktop the month takes the strip's place: the header grows or shrinks to it. */
const OPEN_MS = 300
/** A day picked in the open month: the outline reaches it, then the month folds to its week. */
const FOLD_AFTER_MS = 170
/** How far the handle must be dragged to open or fold the month. */
const GRAB_PX = 24
/** How far the week must be swiped to change it; below this it springs back. */
const SWIPE_PX = 50
/** A press that moves less than this is still a click. */
const CLICK_SLOP_PX = 6
/** While swiping, the week follows the finger at this rate and fades. */
const SWIPE_FOLLOW = 0.6
const SWIPE_FADE_PX = 300
const SWIPE_MIN_OPACITY = 0.4
/** The liquid darkens as it fills: from nearly white when empty to a mid grey when full. */
const EMPTY_RGB = [244, 244, 246]
const FULL_RGB = [146, 146, 156]

type Shown = { week: string; grid: MonthView; slide: number; dir: number }

const show = (week: string, slide: number, dir: number): Shown => ({ week, grid: monthOfWeek(week), slide, dir })
const indexIn = (grid: MonthView, day: string) => Math.round((Date.parse(day) - Date.parse(grid.start)) / 86_400_000)
const inGrid = (grid: MonthView, day: string) => {
  const k = indexIn(grid, day)
  return k >= 0 && k < grid.rows * 7
}
const sign = (n: number) => (n > 0 ? 1 : n < 0 ? -1 : 0)
const heat = (level: number) => `rgb(${EMPTY_RGB.map((c, j) => Math.round(c + (FULL_RGB[j] - c) * level)).join(',')})`
const dayLabel = (day: string, open: number) => (open ? `${dueLong(day)}, ${open} open` : dueLong(day))

/** A day as a glass: the liquid's height and shade are its open work. */
function Glass({ open }: { open: number }) {
  const level = glassLevel(open)
  return (
    <span className="gl" aria-hidden>
      <span className="lq" style={{ height: `${level * 100}%`, backgroundColor: heat(level) }} />
    </span>
  )
}

type Props = {
  day: string
  today: string
  /** Each day's open work, which fills its glass: open issues due that day, and on today the overdue ones too. */
  work: Map<string, number>
  onPick: (day: string) => void
  /** The days on screen, the week or the open month, each time they change. */
  onShown: (from: string, to: string) => void
}

/**
 * The Daily header: the day's name, a week strip Monday first, and the month it opens into. Every day is a glass
 * that fills with its open work. The selected day carries an outline that slides between cells; the arrows page
 * weeks, or months when open. A desktop shows the week as tall tiles in a centred column, a phone as a row of the
 * month that opens downward.
 */
export function DayStrip({ day, today, work, onPick, onShown }: Props) {
  const phone = usePhone()
  const [shown, setShown] = useState<Shown>(() => show(mondayOf(day), 0, 0))
  const [open, setOpen] = useState(false)
  const [seen, setSeen] = useState(day)
  const grid = useRef<HTMLDivElement>(null)
  const swap = useRef<HTMLDivElement>(null)
  const swapFrom = useRef(0)
  const foldTimer = useRef<ReturnType<typeof setTimeout>>(undefined)
  const swipe = useRef<{ x: number; dx: number; id: number } | null>(null)
  const swiped = useRef(false)
  const grab = useRef<{ y: number; moved: boolean } | null>(null)

  // The day moved by itself (keys, Today, midnight, a pick): bring its week or month into view.
  if (seen !== day) {
    setSeen(day)
    const visible = open ? inGrid(shown.grid, day) : mondayOf(day) === shown.week
    if (!visible) setShown(show(mondayOf(day), shown.slide + 1, sign(Date.parse(day) - Date.parse(seen))))
  }

  useLayoutEffect(() => {
    if (!shown.dir || !grid.current || reducedMotion()) return
    grid.current.animate(
      [
        { opacity: 0, translate: `${shown.dir * SLIDE_PX}px 0` },
        { opacity: 1, translate: '0 0' },
      ],
      { duration: SLIDE_MS, easing: EASE },
    )
  }, [shown.slide, shown.dir])
  // A desktop swaps the strip for the month: ease from the height it had to the new one.
  useLayoutEffect(() => {
    const el = swap.current
    const from = swapFrom.current
    swapFrom.current = 0
    if (!el || !from || reducedMotion()) return
    const to = el.offsetHeight
    if (to === from) return
    el.animate(
      [
        { height: `${from}px`, overflow: 'hidden' },
        { height: `${to}px`, overflow: 'hidden' },
      ],
      { duration: OPEN_MS, easing: EASE },
    )
    el.firstElementChild?.animate([{ opacity: 0 }, { opacity: 1 }], { duration: OPEN_MS, easing: EASE })
  }, [open])
  useLayoutEffect(() => () => clearTimeout(foldTimer.current), [])
  const shownFrom = open ? shown.grid.start : shown.week
  const shownTo = addDays(shownFrom, (open ? shown.grid.rows : 1) * 7 - 1)
  useEffect(() => onShown(shownFrom, shownTo), [shownFrom, shownTo, onShown])

  const page = (by: number) => {
    clearTimeout(foldTimer.current)
    const week = open ? shiftMonth(shown.week, by) : addDays(shown.week, 7 * by)
    setShown(show(week, shown.slide + 1, by))
  }
  const fold = (to: boolean) => {
    clearTimeout(foldTimer.current)
    swapFrom.current = swap.current?.offsetHeight ?? 0
    setOpen(to)
  }
  const pick = (d: string) => {
    if (swiped.current) return
    onPick(d)
    if (!open) return
    // The outline slides to the day first; then the month folds to that week, which is in this same grid.
    foldTimer.current = setTimeout(() => {
      swapFrom.current = swap.current?.offsetHeight ?? 0
      setShown((s) => ({ ...s, week: mondayOf(d) }))
      setOpen(false)
    }, FOLD_AFTER_MS)
  }

  const { grid: g } = shown
  const row = Math.round(indexIn(g, shown.week) / 7)
  const k = indexIn(g, day)
  const puckIn = inGrid(g, day)
  const puck: CSSProperties = {
    left: `calc(${puckIn ? k % 7 : 0} * 100% / 7)`,
    top: `calc(var(--rh) * ${puckIn ? Math.floor(k / 7) : 0})`,
    opacity: puckIn ? 1 : 0,
  }

  const onSwipeDown = (e: PointerEvent<HTMLDivElement>) => {
    if (open || e.button !== 0) return
    swipe.current = { x: e.clientX, dx: 0, id: e.pointerId }
    swiped.current = false
  }
  const onSwipeMove = (e: PointerEvent<HTMLDivElement>) => {
    const s = swipe.current
    const el = grid.current
    if (!s || !el || s.id !== e.pointerId) return
    s.dx = e.clientX - s.x
    if (Math.abs(s.dx) <= CLICK_SLOP_PX) return
    if (!swiped.current) e.currentTarget.setPointerCapture(e.pointerId)
    swiped.current = true
    el.style.transition = 'none'
    el.style.translate = `${s.dx * SWIPE_FOLLOW}px 0`
    el.style.opacity = String(Math.max(SWIPE_MIN_OPACITY, 1 - Math.abs(s.dx) / SWIPE_FADE_PX))
  }
  const onSwipeEnd = () => {
    const s = swipe.current
    swipe.current = null
    const el = grid.current
    if (!s || !el) return
    el.style.transition = ''
    el.style.translate = ''
    el.style.opacity = ''
    if (Math.abs(s.dx) > SWIPE_PX) page(s.dx < 0 ? 1 : -1)
    // The click that ends a swipe must not pick the day under the pointer.
    setTimeout(() => (swiped.current = false))
  }
  const swipes = { onPointerDown: onSwipeDown, onPointerMove: onSwipeMove, onPointerUp: onSwipeEnd, onPointerCancel: onSwipeEnd }

  const onGrabDown = (e: PointerEvent<HTMLButtonElement>) => {
    grab.current = { y: e.clientY, moved: false }
    e.currentTarget.setPointerCapture(e.pointerId)
  }
  const onGrabMove = (e: PointerEvent<HTMLButtonElement>) => {
    const d = grab.current
    if (!d) return
    const dy = e.clientY - d.y
    if (Math.abs(dy) > CLICK_SLOP_PX) d.moved = true
    if (dy > GRAB_PX && !open) fold(true)
    if (dy < -GRAB_PX && open) fold(false)
  }
  const onGrabUp = () => {
    const d = grab.current
    grab.current = null
    if (d && !d.moved) fold(!open)
  }

  const away = day !== today
  const title = dayTitle(day, today)
  const monthName = `${MONTH_LONG[g.month]} ${g.year}`
  const openOf = (d: string) => work.get(d) ?? 0

  const controls = (
    <>
      <span className="grow" />
      {away && (
        <button className="btn cal-today" onClick={() => onPick(today)}>
          Today
        </button>
      )}
      <button className="icon-btn cal-nav" onClick={() => page(-1)} aria-label={open ? 'Previous month' : 'Previous week'} data-tip={open ? 'Previous month' : 'Previous week'}>
        <Icon name="chevron-left" />
      </button>
      <button className="icon-btn cal-nav" onClick={() => page(1)} aria-label={open ? 'Next month' : 'Next week'} data-tip={open ? 'Next month' : 'Next week'}>
        <Icon name="chevron-right" />
      </button>
    </>
  )

  const month = (
    <div className="cal-body">
      <div className="cal-wd" aria-hidden>
        {WEEKDAYS.map((w, i) => (
          <span key={i}>{w}</span>
        ))}
      </div>
      <div className="cal-vp" style={{ height: `calc(var(--rh) * ${open ? g.rows : 1})` }} {...swipes}>
        <div
          key={shown.slide}
          ref={grid}
          className="cal-grid"
          role="grid"
          aria-label={monthName}
          style={{ transform: `translateY(calc(var(--rh) * ${open ? 0 : -row}))` }}
        >
          <span className="puck" style={puck} aria-hidden>
            <i />
          </span>
          {Array.from({ length: g.rows * 7 }, (_, i) => {
            const d = addDays(g.start, i)
            const n = openOf(d)
            const cls = [
              'cday',
              d === day && 'on',
              d === today && 'today',
              d < today && 'past',
              Number(d.slice(5, 7)) - 1 !== g.month && 'out',
              n > 0 && 'has',
            ]
            return (
              <button
                key={d}
                className={cls.filter(Boolean).join(' ')}
                data-day={d}
                aria-label={dayLabel(d, n)}
                aria-pressed={d === day}
                tabIndex={open || Math.floor(i / 7) === row ? 0 : -1}
                onClick={() => pick(d)}
              >
                <span className="cg">
                  <Glass open={n} />
                  <span className="dn">{Number(d.slice(8))}</span>
                </span>
              </button>
            )
          })}
        </div>
      </div>
    </div>
  )

  const handle = (
    <button
      className="grab"
      aria-label={open ? 'Fold to the week' : 'Open the month'}
      aria-expanded={open}
      data-tip={open ? 'Fold to the week' : 'Open the month'}
      onPointerDown={onGrabDown}
      onPointerMove={onGrabMove}
      onPointerUp={onGrabUp}
      onPointerCancel={() => (grab.current = null)}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault()
          fold(!open)
        }
      }}
    />
  )

  if (phone) {
    // Today, Tomorrow and Yesterday carry their date beside them; any other day is its date already.
    const date = shortDay(day, today)
    return (
      <div className={open ? 'calwrap open' : 'calwrap'}>
        <div className="cal-top">
          {open ? (
            <span className="ttl">{monthName}</span>
          ) : (
            <>
              <span className="ttl">{title}</span>
              {title !== date && <span className="sub">{date}</span>}
            </>
          )}
          {controls}
        </div>
        {month}
        {handle}
      </div>
    )
  }

  const week = Array.from({ length: 7 }, (_, n) => addDays(shown.week, n))
  const at = week.indexOf(day)
  return (
    <div className={open ? 'dhead open' : 'dhead'}>
      <div className="dh-top">
        <span className="dh-ttl">{open ? monthName : title}</span>
        {!open && <span className="dh-sub">{longDay(day, today)}</span>}
        {controls}
      </div>
      <div className="dh-swap" ref={swap}>
        {open ? (
          month
        ) : (
          <div className="dstrip-vp" {...swipes}>
            <div key={shown.slide} ref={grid} className="dstrip" role="grid" aria-label={monthName}>
              <span className="dsel" style={{ left: `calc(${Math.max(at, 0)} * (100% + var(--gap)) / 7)`, opacity: at < 0 ? 0 : 1 }} aria-hidden />
              {week.map((d, n) => (
                <button
                  key={d}
                  className={['sd', d === day && 'on', d === today && 'today', d < today && 'past', openOf(d) > 0 && 'has'].filter(Boolean).join(' ')}
                  data-day={d}
                  aria-label={dayLabel(d, openOf(d))}
                  aria-pressed={d === day}
                  onClick={() => pick(d)}
                >
                  <Glass open={openOf(d)} />
                  <span className="w">{d === today ? 'Today' : WEEKDAY_NAMES[n]}</span>
                  <span className="num">{Number(d.slice(8))}</span>
                </button>
              ))}
            </div>
          </div>
        )}
      </div>
      {handle}
    </div>
  )
}
