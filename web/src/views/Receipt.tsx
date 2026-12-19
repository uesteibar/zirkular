import { useEffect, useRef } from 'react'
import { Icon } from '../ui/icons'
import { reducedMotion } from '../ui/state'
import { useAgentNames } from './inboxGroup/shared'
import { RECEIPT_MS } from './inboxReceipt'

export const RECEIPT_FOLD_MS = 240

type ReceiptProps = {
  /** What was sent, in a few words. */
  summary: string
  /** The request, or the issue of a bundle. */
  title: string
  /** Who reads it. */
  askers: string[]
  /** More than one answer went out: a bundle. */
  many?: boolean
  /** The receipt sits above a bundle, whose column is a little narrower. */
  grp?: boolean
  onUndo: () => void
  /** The receipt folded away by itself. */
  onGone: () => void
}

/**
 * One line above the request that came next: what you sent, who reads it, and Undo. It folds away
 * by itself after a few seconds; hovering it holds it.
 */
export function Receipt({ summary, title, askers, many, grp, onUndo, onGone }: ReceiptProps) {
  const names = useAgentNames(askers)
  const root = useRef<HTMLDivElement>(null)
  const left = useRef(RECEIPT_MS)
  const since = useRef(0)
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined)
  const folding = useRef(false)
  const gone = useRef(onGone)
  gone.current = onGone

  const fold = () => {
    folding.current = true
    const el = root.current
    if (!el || reducedMotion()) return gone.current()
    el.style.overflow = 'hidden'
    const anim = el.animate(
      [
        { height: el.offsetHeight + 'px', opacity: 1 },
        { height: '0px', opacity: 0, paddingTop: '0px' },
      ],
      { duration: RECEIPT_FOLD_MS, easing: 'cubic-bezier(.22,1,.36,1)', fill: 'forwards' },
    )
    anim.onfinish = () => gone.current()
  }
  const start = () => {
    if (folding.current) return
    clearTimeout(timer.current)
    since.current = Date.now()
    timer.current = setTimeout(fold, left.current)
  }
  const hold = () => {
    if (folding.current) return
    clearTimeout(timer.current)
    left.current = Math.max(0, left.current - (Date.now() - since.current))
  }
  useEffect(() => {
    start()
    return () => clearTimeout(timer.current)
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <div className={'rq-receipt' + (grp ? ' grp' : '')} ref={root} role="status">
      <div className="rq-receipt-in" onMouseEnter={hold} onMouseLeave={start} onFocus={hold} onBlur={start}>
        <span className="rq-receipt-ck">
          <Icon name="check" size="sm" />
        </span>
        <span className="rq-receipt-a">{summary}</span>
        <span className="rq-receipt-q">
          {title} · {names} reads {many ? 'them' : 'it'} on its next sync
        </span>
        <button className="rq-receipt-undo" onClick={onUndo}>
          Undo
        </button>
      </div>
    </div>
  )
}
