import { useLayoutEffect, useRef, type KeyboardEvent, type Ref } from 'react'
import { KEY_MIN, laterBy } from './dueTime'
import { reducedMotion } from './state'

const DIGIT_TRAVEL_PX = 7
const DIGIT_MOTION: KeyframeAnimationOptions = { duration: 160, easing: 'cubic-bezier(.22,1,.36,1)' }

type Props = {
  ref: Ref<HTMLInputElement>
  time: string
  /** What is typed so far, null when nothing is: the digits show then. */
  typed: string | null
  /** The typed text is no time of day. */
  refused: boolean
  onType: (text: string) => void
  /** The field took the focus: from here on the picker waits for Done. */
  onFocus: () => void
  /** The field lost the focus. */
  onLeave: () => void
  onTime: (time: string) => void
  onEnter: () => void
}

/**
 * The time as a text field. While nobody types, the digits lie under the clear text of the input, so the ones that
 * change can roll; typing shows the text itself.
 */
export function TimeField({ ref, time, typed, refused, onType, onFocus, onLeave, onTime, onEnter }: Props) {
  const digits = useRef<HTMLSpanElement>(null)
  const shown = useRef(time)

  useLayoutEffect(() => {
    const before = shown.current
    shown.current = time
    const box = digits.current
    if (!box || before === time) return
    const input = box.parentElement!.querySelector('input')!
    // The next key press replaces the time that came from the ruler or a key.
    if (typed === null && document.activeElement === input) input.select()
    if (typed !== null || reducedMotion()) return
    const from = time > before ? DIGIT_TRAVEL_PX : -DIGIT_TRAVEL_PX
    Array.from(box.children).forEach((digit, i) => {
      if (before[i] === time[i]) return
      digit.getAnimations().forEach((a) => a.cancel())
      digit.animate([{ transform: `translateY(${from}px)`, opacity: 0 }, { transform: 'none', opacity: 1 }], DIGIT_MOTION)
    })
  }, [time, typed])

  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    const by = KEY_MIN[e.key]
    if (!by && e.key !== 'Enter') return
    e.preventDefault()
    if (by) onTime(laterBy(time, by))
    else onEnter()
  }

  return (
    <span className={'due-time' + (typed !== null ? ' typing' : '') + (refused ? ' refused' : '')}>
      <span ref={digits} className="due-digits" aria-hidden>
        {typed ?? [...time].map((d, i) => <i key={i}>{d}</i>)}
      </span>
      <input
        ref={ref}
        aria-label="Time"
        aria-invalid={refused || undefined}
        autoComplete="off"
        spellCheck={false}
        inputMode="numeric"
        value={typed ?? time}
        onChange={(e) => onType(e.target.value)}
        onFocus={(e) => {
          e.currentTarget.select()
          onFocus()
        }}
        // A press on the time places no caret in it: until someone types it stays selected, so a key replaces it.
        onMouseDown={(e) => typed === null && document.activeElement === e.currentTarget && e.preventDefault()}
        onClick={(e) => typed === null && e.currentTarget.select()}
        onBlur={onLeave}
        onKeyDown={onKeyDown}
      />
    </span>
  )
}
