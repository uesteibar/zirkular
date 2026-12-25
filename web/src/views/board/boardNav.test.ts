import { describe, expect, it } from 'vitest'
import { boardStep, type BoardGrid } from './boardNav'

// Two lanes of three columns.
const grid: BoardGrid = [
  [['a', 'b'], [], ['c']],
  [['d'], ['e'], []],
]

describe('moving on the board', () => {
  it.each([
    [null, 'down', 'a'],
    [null, 'up', null],
    [null, 'right', null],
    ['a', 'down', 'b'],
    ['b', 'down', 'd'],
    ['d', 'up', 'b'],
    ['a', 'up', 'a'],
    ['c', 'down', 'c'],
    ['b', 'right', 'c'],
    ['c', 'left', 'a'],
    ['a', 'left', 'a'],
    ['e', 'left', 'd'],
    ['e', 'up', 'e'],
  ] as const)('from %s, %s goes to %s', (from, move, to) => {
    expect(boardStep(grid, from, move)).toBe(to)
  })
})
