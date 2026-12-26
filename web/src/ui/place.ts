/** A popover stays this far inside the edge of the panel it opens from. */
export const POPOVER_EDGE_PX = 8

type Span = { left: number; right: number }

/**
 * Left edge for a popover hung under `trigger`: right-aligned to a trigger in the right half of `bounds`,
 * left-aligned to one in the left half; never closer than the edge gap to either side of `bounds`.
 */
export function popoverLeft(trigger: Span, width: number, bounds: Span): number {
  const min = bounds.left + POPOVER_EDGE_PX
  const max = bounds.right - POPOVER_EDGE_PX - width
  const rightHalf = trigger.left + trigger.right > bounds.left + bounds.right
  const left = rightHalf ? trigger.right - width : trigger.left
  return Math.max(min, Math.min(left, max))
}

/** The room between a trigger and the popover that hangs from it. */
const POPOVER_GAP_PX = 6

/** The heights of a popover that grows: as it is, at its tallest without the reader asking for more, and with everything open. */
type Heights = { now: number; most: number; full: number }

/**
 * Top edge for a popover that can grow. The side is chosen once, for the full height, so growing never flips it: under
 * the trigger it grows down, above it up. With too little room on both sides it hangs under the trigger and gives way.
 */
export function popoverTop(trigger: { top: number; bottom: number }, { now, most, full }: Heights, windowHeight: number): number {
  const under = trigger.bottom + POPOVER_GAP_PX
  const floor = windowHeight - POPOVER_EDGE_PX
  if (under + full <= floor) return under
  if (trigger.top - POPOVER_GAP_PX - full >= POPOVER_EDGE_PX) return trigger.top - POPOVER_GAP_PX - now
  return Math.max(POPOVER_EDGE_PX, Math.min(under, floor - most))
}

/** The white content panel when the trigger is inside it, otherwise the whole window. */
export function boundsFor(trigger: Span): Span {
  const panel = document.querySelector('.main')?.getBoundingClientRect()
  if (panel && trigger.left >= panel.left && trigger.right <= panel.right) return panel
  return { left: 0, right: window.innerWidth }
}

/**
 * Height for a scrolling list capped at `max` so the cut falls between two rows: the bottom edge of the
 * last row that fits whole, plus the list's bottom padding. Undefined when everything fits.
 */
export function listHeightOnRow(rowBottoms: number[], max: number, bottomPad: number): number | undefined {
  const last = rowBottoms[rowBottoms.length - 1]
  if (last === undefined || last + bottomPad <= max) return undefined
  const fit = rowBottoms.filter((b) => b + bottomPad <= max)
  return fit.length ? fit[fit.length - 1]! + bottomPad : undefined
}

type Box = Span & { top: number; bottom: number }
type Size = { width: number; height: number }

/** The room between a table and the tools at its right. */
const TABLE_TOOLS_GAP_PX = 20

/**
 * The tools of the table the caret is in: a column at its right, level with its top, or a row above it when `view` has
 * no room there or `beside` is null. A row that would cover the caret's cell goes under the cell.
 */
export function tableToolsPlace({ table, cell, view }: { table: Box; cell: Box; view: Box }, { beside, above }: { beside: Size | null; above: Size }) {
  const within = (at: number, from: number, to: number) => Math.max(from + POPOVER_EDGE_PX, Math.min(at, to - POPOVER_EDGE_PX))
  const left = table.right + TABLE_TOOLS_GAP_PX
  if (beside && left + beside.width + POPOVER_EDGE_PX <= view.right) return { across: false, left, top: within(table.top, view.top, view.bottom - beside.height) }
  const over = within(table.top - POPOVER_GAP_PX - above.height, view.top, view.bottom - above.height)
  return {
    across: true,
    left: within(table.left, view.left, view.right - above.width),
    top: over + above.height <= cell.top ? over : cell.bottom + POPOVER_GAP_PX,
  }
}
