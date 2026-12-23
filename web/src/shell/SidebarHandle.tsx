import { useRef, useState } from 'react'
import { useUi } from '../ui/state'
import { sidebarAt, SIDEBAR_MAX_WIDTH, SIDEBAR_MIN_WIDTH } from './sidebarWidth'

/** A pointer that moves less than this since the press is a click, not a drag. */
const DRAG_SLOP_PX = 2
const SNAP_ANIMATION_MS = 220
const RESIZING_CLASS = 'side-resizing'
const RAIL_LABEL = 'icons only'

type Press = { startX: number; startWidth: number; moved: boolean }

/** The sidebar's right edge: drag to set its width, drag far left to fold it to the rail, double-click to reset. */
export function SidebarHandle() {
  const press = useRef<Press | null>(null)
  const snapTimer = useRef<ReturnType<typeof setTimeout>>(undefined)
  const [tip, setTip] = useState({ x: 0, y: 0, text: '', show: false })

  const down = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return
    e.preventDefault()
    e.currentTarget.setPointerCapture(e.pointerId)
    const { width } = e.currentTarget.previousElementSibling!.getBoundingClientRect()
    press.current = { startX: e.clientX, startWidth: width, moved: false }
  }
  const move = (e: React.PointerEvent<HTMLDivElement>) => {
    const p = press.current
    if (!p || (!p.moved && Math.abs(e.clientX - p.startX) < DRAG_SLOP_PX)) return
    const ui = useUi.getState()
    if (!p.moved) {
      p.moved = true
      ui.setSideDragging(true)
      document.body.classList.add(RESIZING_CLASS)
    }
    const x = p.startWidth + e.clientX - p.startX
    const shape = sidebarAt(x, ui.sideWidth)
    if (shape.rail !== ui.sideRail) {
      // Crossing the snap line is one jump: it glides, the rest of the drag does not.
      ui.setSideSnapping(true)
      clearTimeout(snapTimer.current)
      snapTimer.current = setTimeout(() => useUi.getState().setSideSnapping(false), SNAP_ANIMATION_MS)
    }
    ui.setSide(shape, false)
    const limit = x > SIDEBAR_MAX_WIDTH ? ' · max' : x < SIDEBAR_MIN_WIDTH && !shape.rail ? ' · min' : ''
    setTip({ x: e.clientX, y: e.clientY, text: shape.rail ? RAIL_LABEL : `${shape.width} px${limit}`, show: true })
  }
  const end = () => {
    const p = press.current
    press.current = null
    if (!p?.moved) return
    document.body.classList.remove(RESIZING_CLASS)
    setTip((t) => ({ ...t, show: false }))
    const ui = useUi.getState()
    ui.setSideDragging(false)
    ui.setSide({ rail: ui.sideRail, width: ui.sideWidth })
  }

  return (
    <>
      <div
        className="side-handle"
        aria-hidden="true"
        onPointerDown={down}
        onPointerMove={move}
        onPointerUp={end}
        onPointerCancel={end}
        onDoubleClick={() => useUi.getState().resetSide()}
      />
      <div className={'side-drag-tip' + (tip.show ? ' show' : '')} style={{ left: tip.x + 14, top: tip.y + 14 }} aria-hidden="true">
        {tip.text}
      </div>
    </>
  )
}
