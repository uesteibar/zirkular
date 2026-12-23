import { useEffect, useLayoutEffect, useMemo, useRef, type CSSProperties, type KeyboardEvent, type PointerEvent } from 'react'
import { pad } from './dueDate'
import { fling, glide, KEY_MIN, LAST_MINUTE, LAST_STEP, laterBy, minutesOf, stepAt, STEP_MIN, stepOf, STEPS, STEPS_PER_HOUR, type Motion } from './dueTime'
import { isMobile, reducedMotion } from './state'

/** The room between two ticks. The styles take it from `--step`, so the ticks and the finger agree. */
const STEP_PX = 10
const STEP_PX_PHONE = 13
/** Moved less than this, a press is a tap: the ruler goes to that place. */
const TAP_SLOP_PX = 4
/** A hand that waited this long before letting go throws nothing. */
const STILL_MS = 90
/** The speed of the hand is smoothed over its last moves; two events closer than this count as this far apart. */
const NEW_SPEED = 0.6
const MIN_FRAME_MS = 8
/** This much scrolling is one step. */
const WHEEL_PX = 40
/** Farther than this from its place, in steps, a ruler is seen to move. */
const MOVING_STEPS = 0.5
const HOURS = 24
const RULER_KEY_MIN: Record<string, number> = { ...KEY_MIN, ArrowRight: STEP_MIN, ArrowLeft: -STEP_MIN }

/** The ticks of the day. The ones past `last` are dim: the ruler cannot go there. */
const ticks = (last: number) =>
  Array.from({ length: STEPS + 1 }, (_, i) => {
    const hour = i / STEPS_PER_HOUR
    const off = last < LAST_STEP && i > last ? ' off' : ''
    return Number.isInteger(hour) ? (
      <i key={i} className={'hour' + off} style={{ left: `calc(var(--step) * ${i})` }}>
        <span>{pad(hour % HOURS)}</span>
      </i>
    ) : (
      <i key={i} className={off.trim() || undefined} style={{ left: `calc(var(--step) * ${i})` }} />
    )
  })

type Drag = { id: number; startX: number; x: number; at: number; speed: number; moved: boolean; caught: boolean }
type Props = {
  time: string
  /** Closed, it has no height and takes no focus. */
  open: boolean
  onTime: (time: string) => void
  onEnter: () => void
  /** The latest step it can go to, for a day that is not over. */
  last?: number
}

/**
 * The day as a ruler with a tick each quarter of an hour, under a fixed pin. It follows the hand one to one, coasts when
 * thrown, and rests on a tick; a tap, the wheel and the arrow keys move it too. Its place is drawn outside React: a
 * frame of a throw renders nothing until the time under the pin changes.
 */
export function TimeRuler({ time, open, onTime, onEnter, last = LAST_STEP }: Props) {
  const box = useRef<HTMLDivElement>(null)
  const track = useRef<HTMLDivElement>(null)
  const px = isMobile() ? STEP_PX_PHONE : STEP_PX
  /** Where it is, in steps, and the place it goes to while it is on its way. */
  const place = useRef(stepOf(time))
  const goal = useRef<number | null>(null)
  /** The time this ruler told last: when it comes back as `time`, there is nothing to follow. */
  const told = useRef(time)
  const drag = useRef<Drag | null>(null)
  const frame = useRef(0)
  const tell = useRef(onTime)
  tell.current = onTime
  const marks = useMemo(() => ticks(last), [last])

  const draw = (at: number) => {
    place.current = at
    track.current!.style.transform = `translateX(${-at * px}px)`
  }
  const say = (at: string) => {
    if (at === told.current) return
    told.current = at
    tell.current(at)
  }
  const halt = () => {
    cancelAnimationFrame(frame.current)
    frame.current = 0
    goal.current = null
  }
  const run = (motion: Motion, onPlace?: (place: number) => void) => {
    cancelAnimationFrame(frame.current)
    const since = performance.now()
    const next = (now: number) => {
      const { place: at, resting } = motion(reducedMotion() ? Infinity : Math.max(0, now - since))
      draw(at)
      onPlace?.(at)
      if (resting) halt()
      else frame.current = requestAnimationFrame(next)
    }
    next(since)
  }
  const goTo = (to: number) => {
    goal.current = to
    run(glide(place.current, to))
  }
  /** Sent by hand to a step: the time is known at once, the ruler follows. */
  const send = (to: number) => {
    const step = Math.max(0, Math.min(last, Math.round(to)))
    goTo(step)
    say(stepAt(step))
  }

  useLayoutEffect(() => {
    draw(place.current)
    return halt
    // Drawn once here; from then on every move draws itself.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  // A time set elsewhere (typed, a key, the first one): the ruler goes there, and is just there while it is closed.
  const wasOpen = useRef(open)
  useLayoutEffect(() => {
    if (time !== told.current) {
      told.current = time
      if (wasOpen.current) goTo(stepOf(time))
      else {
        halt()
        draw(stepOf(time))
      }
    }
    wasOpen.current = open
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [time, open])

  // React listens to the wheel passively, and this one must not scroll the page.
  const sendNow = useRef(send)
  sendNow.current = send
  useEffect(() => {
    const el = box.current!
    let rolled = 0
    const onWheel = (e: WheelEvent) => {
      if (e.ctrlKey) return
      e.preventDefault()
      rolled += Math.abs(e.deltaX) > Math.abs(e.deltaY) ? e.deltaX : e.deltaY
      const steps = Math.trunc(rolled / WHEEL_PX)
      if (!steps || drag.current) return
      rolled -= steps * WHEEL_PX
      sendNow.current((goal.current ?? place.current) + steps)
    }
    el.addEventListener('wheel', onWheel, { passive: false })
    return () => el.removeEventListener('wheel', onWheel)
  }, [])

  const onDown = (e: PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0 || drag.current) return
    // The time field keeps the focus: one can drag and then type.
    e.preventDefault()
    const caught = goal.current !== null && Math.abs(goal.current - place.current) >= MOVING_STEPS
    halt()
    e.currentTarget.setPointerCapture(e.pointerId)
    drag.current = { id: e.pointerId, startX: e.clientX, x: e.clientX, at: e.timeStamp, speed: 0, moved: false, caught }
  }
  const onMove = (e: PointerEvent<HTMLDivElement>) => {
    const d = drag.current
    if (!d || d.id !== e.pointerId) return
    if (!d.moved && Math.abs(e.clientX - d.startX) < TAP_SLOP_PX) return
    const by = -(e.clientX - d.x) / px
    d.speed = d.speed * (1 - NEW_SPEED) + (by / Math.max(MIN_FRAME_MS, e.timeStamp - d.at)) * NEW_SPEED
    d.moved = true
    d.x = e.clientX
    d.at = e.timeStamp
    draw(Math.max(0, Math.min(last, place.current + by)))
    say(stepAt(place.current))
  }
  const onUp = (e: PointerEvent<HTMLDivElement>) => {
    const d = drag.current
    if (!d || d.id !== e.pointerId) return
    drag.current = null
    const settle = (speed: number) => {
      const motion = fling(place.current, speed, last)
      goal.current = motion(Infinity).place
      run(motion, (at) => say(stepAt(at)))
    }
    if (d.moved) return settle(e.timeStamp - d.at > STILL_MS || reducedMotion() ? 0 : d.speed)
    // A press that stops a moving ruler only stops it.
    if (d.caught || e.type !== 'pointerup') return settle(0)
    const r = e.currentTarget.getBoundingClientRect()
    const away = (e.clientX - r.left - r.width / 2) / px
    if (Math.abs(away) >= MOVING_STEPS) send(place.current + away)
  }
  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === 'Enter') {
      e.preventDefault()
      return onEnter()
    }
    const by = RULER_KEY_MIN[e.key]
    const to = by ? laterBy(time, by) : e.key === 'Home' ? stepAt(0) : e.key === 'End' ? stepAt(last) : null
    if (!to) return
    e.preventDefault()
    onTime(stepOf(to) > last ? stepAt(last) : to)
  }

  return (
    <div className={'ruler-fold' + (open ? ' open' : '')} inert={!open}>
      <div
        ref={box}
        className="ruler"
        style={{ '--step': `${px}px` } as CSSProperties}
        role="slider"
        tabIndex={0}
        aria-label="Time of day"
        aria-valuemin={0}
        aria-valuemax={last < LAST_STEP ? last * STEP_MIN : LAST_MINUTE}
        aria-valuenow={minutesOf(time)}
        aria-valuetext={time}
        onPointerDown={onDown}
        onPointerMove={onMove}
        onPointerUp={onUp}
        onPointerCancel={onUp}
        onKeyDown={onKeyDown}
      >
        <div ref={track} className="ruler-track">
          {marks}
        </div>
        <b className="ruler-pin" />
      </div>
    </div>
  )
}
