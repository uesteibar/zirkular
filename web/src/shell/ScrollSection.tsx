import { useEffect, useRef, type ReactNode } from 'react'
import { useLocation } from 'react-router'

/** What says the reader has taken over the scroll. */
const TAKEOVER = ['wheel', 'touchstart', 'pointerdown', 'keydown'] as const

/**
 * A section that a link can lead to: with `#id` in the address it is scrolled into view. What is above it loads
 * after the first paint and pushes it away, so it is scrolled again as the page changes size, until the reader
 * does anything. Each navigation starts over, also one to the address already on screen.
 */
export function ScrollSection({ id, children }: { id: string; children: ReactNode }) {
  const { hash, key } = useLocation()
  const ref = useRef<HTMLDivElement>(null)

  useEffect(() => {
    const el = ref.current
    if (!el || hash !== `#${id}`) return
    const show = () => el.scrollIntoView({ block: 'start' })
    const sizes = new ResizeObserver(show)
    const stop = () => {
      sizes.disconnect()
      TAKEOVER.forEach((type) => window.removeEventListener(type, stop, true))
    }
    show()
    sizes.observe(el.parentElement!)
    TAKEOVER.forEach((type) => window.addEventListener(type, stop, true))
    return stop
  }, [hash, key, id])

  return (
    <div className="scroll-sec" id={id} ref={ref}>
      {children}
    </div>
  )
}
