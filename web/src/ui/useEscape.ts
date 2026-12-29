import { useCallback, useEffect, useRef, useState } from 'react'

/** The Escape layers that are mounted now, oldest first. Escape goes to the last one only. */
const layers: symbol[] = []

/**
 * Registers a layer (a dialog, a sheet, a menu, a picker, a palette) for as long as it is mounted, and returns a
 * stable check that says whether it is the top one. Mount a layer only while it is open: a layer that stays
 * mounted keeps taking Escape from the ones over it.
 */
export function useEscapeLayer(): () => boolean {
  const [layer] = useState(() => Symbol('escape layer'))
  useEffect(() => {
    layers.push(layer)
    return () => {
      layers.splice(layers.indexOf(layer), 1)
    }
  }, [layer])
  return useCallback(() => layers[layers.length - 1] === layer, [layer])
}

/** A key listener of a layer that runs for every key, and only while the layer is the top one. */
export function whenTopLayer<E>(isTop: () => boolean, handle: (e: E) => void) {
  return (e: E) => {
    if (isTop()) handle(e)
  }
}

/** A key listener of a layer that runs for Escape only, and only while the layer is the top one. */
export function onEscapeWhenTop<E extends { key: string }>(isTop: () => boolean, handle: (e: E) => void) {
  return (e: E) => {
    if (e.key === 'Escape' && isTop()) handle(e)
  }
}

/**
 * Closes the dialog on Escape, unless a layer is over it. A layer that takes the key stops it there, so the dialog under
 * it never sees it once that layer is gone. A key that a field inside the dialog prevented still closes it: the text
 * editor prevents Escape to select a block.
 */
export function useEscape(close: () => void) {
  const isTop = useEscapeLayer()
  const latest = useRef(close)
  latest.current = close
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || !isTop()) return
      e.preventDefault()
      latest.current()
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [isTop])
}
