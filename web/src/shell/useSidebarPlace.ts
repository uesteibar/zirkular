import type { CSSProperties } from 'react'
import { useUi } from '../ui/state'
import { SIDEBAR_RAIL_WIDTH } from './sidebarWidth'

/** The edge of the sidebar, for whatever moves with it: its width as `--side-w`, and the classes that say how it gets there. */
export function useSidebarPlace(): { state: string; style: CSSProperties } {
  const rail = useUi((s) => s.sideRail)
  const width = useUi((s) => s.sideWidth)
  const dragging = useUi((s) => s.sideDragging)
  const snapping = useUi((s) => s.sideSnapping)
  return {
    state: (rail ? ' rail' : '') + (dragging ? ' side-dragging' : '') + (snapping ? ' side-snapping' : ''),
    style: { '--side-w': `${rail ? SIDEBAR_RAIL_WIDTH : width}px` } as CSSProperties,
  }
}
