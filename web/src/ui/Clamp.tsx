import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { Icon } from './icons'
import { reducedMotion } from './state'

/** Longest a description or a comment shows before it is cut. Android keeps the same numbers. */
export const DESCRIPTION_LINES = 16
export const COMMENT_LINES = 5

/** How long the box takes to open and close. */
const MOTION_MS = 220
/** Content this close to the limit is not cut: a few pixels do not deserve a control. */
const CUT_SLACK_PX = 2

type Phase = 'cut' | 'opening' | 'open' | 'preclose' | 'closing'

/**
 * Shows at most `lines` rendered lines of what it wraps. Taller content fades out at the cut and gets a
 * "Read all" link that opens it in place. Content that fits is left alone. The state lives here only.
 * A focus inside, such as the caret landing in a cut description, opens it too, and nothing closes it but "Show less".
 */
export function Clamp({ lines, className, children }: { lines: number; className?: string; children: ReactNode }) {
  const box = useRef<HTMLDivElement>(null)
  const inner = useRef<HTMLDivElement>(null)
  const timer = useRef<number | undefined>(undefined)
  const [phase, setPhase] = useState<Phase>('cut')
  const [limit, setLimit] = useState(0)
  const [full, setFull] = useState(0)
  const cut = limit > 0 && full > limit + CUT_SLACK_PX

  useLayoutEffect(() => {
    const el = inner.current
    const outer = box.current
    if (!el || !outer) return
    const measure = () => {
      setLimit(parseFloat(getComputedStyle(outer).lineHeight) * lines || 0)
      setFull(el.offsetHeight)
    }
    measure()
    const watch = new ResizeObserver(measure)
    watch.observe(el)
    watch.observe(outer)
    return () => watch.disconnect()
  }, [lines])

  useEffect(() => () => window.clearTimeout(timer.current), [])

  const after = (next: Phase) => {
    window.clearTimeout(timer.current)
    timer.current = window.setTimeout(() => setPhase(next), MOTION_MS + 20)
  }

  const open = useCallback(() => {
    if (reducedMotion()) return setPhase('open')
    setPhase('opening')
    after('open')
  }, [])

  const close = () => {
    const finish = () => {
      const top = box.current?.getBoundingClientRect().top ?? 0
      if (top < 0) box.current?.scrollIntoView({ block: 'start' })
    }
    if (reducedMotion()) {
      setPhase('cut')
      return finish()
    }
    // One frame at the full height, so the box has a height to shrink from.
    setPhase('preclose')
    requestAnimationFrame(() => {
      setPhase('closing')
      after('cut')
      window.setTimeout(finish, MOTION_MS + 20)
    })
  }

  const expanded = phase === 'open' || phase === 'opening' || phase === 'preclose'
  const maxHeight = !cut ? undefined : phase === 'open' ? undefined : phase === 'opening' || phase === 'preclose' ? full : limit
  const animating = phase === 'opening' || phase === 'closing'

  return (
    <div className={['clamp', className].filter(Boolean).join(' ')}>
      <div
        ref={box}
        className={'clamp-box' + (animating ? ' moving' : '')}
        style={{ maxHeight }}
        onFocusCapture={() => {
          if (expanded) return
          if (cut) open()
          else setPhase('open')
        }}
      >
        <div ref={inner}>{children}</div>
        {cut && <div className={'clamp-fade' + (expanded ? ' off' : '')} aria-hidden="true" />}
      </div>
      {cut && (
        <button type="button" className="clamp-ctl" aria-expanded={expanded} onClick={() => (expanded ? close() : open())}>
          {expanded ? 'Show less' : 'Read all'}
          <Icon name={expanded ? 'chevron-up' : 'chevron-down'} />
        </button>
      )}
    </div>
  )
}
