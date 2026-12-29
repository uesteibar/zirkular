import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { Icon } from './icons'
import { boundsFor, popoverLeft } from './place'
import { isMobile } from './state'
import { useEscapeLayer } from './useEscape'

type Props = {
  icon: string
  label: string
  /** A badge next to the label, such as the number of active filters. */
  badge?: number
  title: string
  children: (close: () => void) => ReactNode
}

/**
 * A button that opens a panel hanging from its trigger, 8 px inside the content panel, or a bottom sheet on a phone.
 * Escape and a press outside close it and the focus returns to the button.
 */
export function PopoverButton({ icon, label, badge, title, children }: Props) {
  const [open, setOpen] = useState(false)
  const button = useRef<HTMLButtonElement>(null)
  const close = () => setOpen(false)
  return (
    <>
      <button
        ref={button}
        className={'btn ghost view-btn' + (open ? ' open' : '')}
        aria-haspopup="dialog"
        aria-expanded={open}
        aria-label={label}
        onClick={() => {
          // The keyboard of a field behind the panel must not stay up.
          ;(document.activeElement as HTMLElement | null)?.blur?.()
          setOpen((o) => !o)
        }}
      >
        <Icon name={icon} size="sm" />
        <span className="lbl">{label}</span>
        {!!badge && <span className="view-badge">{badge}</span>}
      </button>
      {open && (
        <Panel anchor={button} title={title} onClose={close}>
          {children(close)}
        </Panel>
      )}
    </>
  )
}

/** The panel of a popover: under `anchor` (or `above` it), or a bottom sheet on a phone. */
export function Panel({ anchor, title, onClose, className, above, children }: { anchor: { current: Element | null }; above?: boolean; className?: string; title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDivElement>(null)
  const sheet = isMobile()
  const [pos, setPos] = useState<{ left: number; top?: number; bottom?: number } | null>(null)

  useLayoutEffect(() => {
    if (sheet || !ref.current || !anchor.current) return
    const r = anchor.current.getBoundingClientRect()
    const w = ref.current.offsetWidth
    setPos({ left: popoverLeft(r, w, boundsFor(r)), ...(above ? { bottom: window.innerHeight - r.top + 6 } : { top: r.bottom + 6 }) })
  }, [anchor, sheet, above])

  const isTop = useEscapeLayer()
  useEffect(() => {
    ref.current?.querySelector<HTMLElement>('button, input, [tabindex]')?.focus({ preventScroll: true })
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || !isTop()) return
      e.preventDefault()
      e.stopPropagation()
      onClose()
    }
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node
      if (ref.current?.contains(t) || anchor.current?.contains(t)) return
      onClose()
    }
    document.addEventListener('keydown', onKey, true)
    document.addEventListener('pointerdown', onDown, true)
    return () => {
      document.removeEventListener('keydown', onKey, true)
      document.removeEventListener('pointerdown', onDown, true)
    }
    // The handlers only read refs and `onClose`, which closes over stable state setters.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  return createPortal(
    <>
      {sheet && <div className="menu-scrim" />}
      <div
        ref={ref}
        className={'pop' + (className ? ' ' + className : '') + (sheet ? ' pop-sheet' : '')}
        role="dialog"
        aria-label={title}
        style={sheet ? undefined : (pos ?? { left: -9999, top: -9999 })}
      >
        {sheet && <div className="msheet-h">{title}</div>}
        {children}
      </div>
    </>,
    document.body,
  )
}
