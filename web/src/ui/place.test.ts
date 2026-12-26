import { describe, expect, it } from 'vitest'
import { listHeightOnRow, popoverLeft, popoverTop, tableToolsPlace } from './place'

const panel = { left: 250, right: 1434 }
const window = { left: 0, right: 1440 }

describe('popoverLeft', () => {
  it('hangs from the left edge of a trigger in the left half', () => {
    expect(popoverLeft({ left: 400, right: 480 }, 264, panel)).toBe(400)
  })

  it('hangs from the right edge of a trigger in the right half', () => {
    expect(popoverLeft({ left: 1263, right: 1332 }, 264, panel)).toBe(1068)
  })

  it('stays 8 px inside the panel even when the trigger is at its edge', () => {
    expect(popoverLeft({ left: 1380, right: 1432 }, 264, panel)).toBe(1162)
  })

  it('stays 8 px inside the left edge too', () => {
    expect(popoverLeft({ left: 252, right: 270 }, 264, panel)).toBe(258)
  })

  it('uses the window when the trigger is outside the panel', () => {
    expect(popoverLeft({ left: 10, right: 200 }, 264, window)).toBe(10)
  })
})

describe('listHeightOnRow', () => {
  const rows = [36, 68, 100, 132, 164, 196, 228, 260, 292, 324]

  it('cuts after the last row that fits whole', () => {
    expect(listHeightOnRow(rows, 300, 4)).toBe(296)
  })

  it('keeps the whole list when it fits', () => {
    expect(listHeightOnRow(rows.slice(0, 3), 300, 4)).toBeUndefined()
  })
})

describe('popoverTop', () => {
  const WINDOW = 800
  /** A trigger 20 high, and a popover that is 300 now, 330 in a longer month, 390 with all it can open. */
  const top = (at: number, now = 300) => popoverTop({ top: at, bottom: at + 20 }, { now, most: now + 30, full: 390 }, WINDOW)

  it('hangs under the trigger when all it can grow to fits there, and stays there when it grows', () => {
    expect(top(100)).toBe(126)
    expect(top(100, 360)).toBe(126)
  })

  it('stands on the trigger when it could outgrow the room under it, and grows up from there', () => {
    expect(top(600)).toBe(294)
    expect(top(600, 360)).toBe(234)
  })

  it('with too little room on both sides hangs under the trigger while it fits, then moves up only as far as it must', () => {
    expect(top(390)).toBe(416)
    expect(top(390, 360)).toBe(402)
  })

  it('never starts above the window', () => {
    expect(popoverTop({ top: 200, bottom: 220 }, { now: 300, most: 330, full: 390 }, 320)).toBe(8)
  })
})

describe('tableToolsPlace', () => {
  const view = { left: 0, right: 800, top: 0, bottom: 600 }
  const sizes = { beside: { width: 120, height: 110 }, above: { width: 300, height: 30 } }
  const table = { left: 40, right: 400, top: 200, bottom: 400 }
  const cell = { left: 40, right: 100, top: 230, bottom: 260 }
  const at = (more: Partial<Parameters<typeof tableToolsPlace>[0]>) => tableToolsPlace({ table, cell, view, ...more }, sizes)

  it('puts the tools at the right of the table, level with its top', () => {
    expect(at({})).toEqual({ across: false, left: 420, top: 200 })
  })

  it('keeps them in view beside a table that is scrolled', () => {
    expect(at({ table: { ...table, top: -300 } }).top).toBe(8)
    expect(at({ table: { ...table, top: 560, bottom: 900 } }).top).toBe(482)
  })

  it('puts them in a row above a table with no room at its right', () => {
    expect(at({ table: { ...table, right: 700 } })).toEqual({ across: true, left: 40, top: 164 })
  })

  it('puts them above the table where they may not be beside it, as on a phone', () => {
    expect(tableToolsPlace({ table, cell, view }, { ...sizes, beside: null })).toEqual({ across: true, left: 40, top: 164 })
  })

  it('keeps the row inside a narrow window', () => {
    expect(at({ view: { ...view, right: 340 }, table: { ...table, right: 330 } }).left).toBe(32)
  })

  it('never covers the cell with the caret: a row with no room above goes under it', () => {
    const top = { table: { ...table, right: 700, top: 10 }, cell: { ...cell, top: 10, bottom: 40 } }
    expect(at(top).top).toBe(46)
  })
})
