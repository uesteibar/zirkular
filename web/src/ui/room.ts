import { useLayoutEffect, useRef, useState } from 'react'
import { flushSync } from 'react-dom'
import { usePhone } from './state'

/** The room, in CSS pixels, from which a list and its open item show side by side. */
export const TWO_COLUMNS_MIN_PX = 900

/**
 * Whether a page shows one thing at a time: the list, or the open item. It goes by the room of the page, the element of `ref`,
 * not of the window, and follows it live. A phone always does, with a look of its own.
 */
export function useOneColumn() {
  const ref = useRef<HTMLDivElement>(null)
  const phone = usePhone()
  /** Null until the page is measured, which is before its first paint. No width means no layout to go by. */
  const [fits, setFits] = useState<boolean | null>(null)
  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const measure = () => setFits(!el.clientWidth || el.clientWidth >= TWO_COLUMNS_MIN_PX)
    measure()
    if (typeof ResizeObserver === 'undefined') return
    // In the same frame as the new size, so the old columns are never painted into it.
    const watch = new ResizeObserver(() => flushSync(measure))
    watch.observe(el)
    return () => watch.disconnect()
  }, [])
  const narrow = !phone && fits === false
  return { ref, phone, narrow, single: phone || narrow, measured: fits !== null }
}

/** The classes of a list with its open item. `one` is the single column of a desktop; a phone goes by its own styles. */
export const columnsClass = (base: string, open: boolean, narrow: boolean) => base + (open ? ' has-sel' : '') + (narrow ? ' one' : '')
