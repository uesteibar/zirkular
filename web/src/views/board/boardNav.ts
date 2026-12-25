/** The cards of the open lanes, as `grid[lane][column]`, top to bottom. */
export type BoardGrid = string[][][]
export type BoardMove = 'up' | 'down' | 'left' | 'right'

/** The card a key goes to from `from`; with no card to start from, only down takes the first one. */
export function boardStep(grid: BoardGrid, from: string | null, move: BoardMove): string | null {
  let at: [number, number, number] | null = null
  grid.forEach((lane, l) => lane.forEach((cards, c) => cards.forEach((key, i) => key === from && (at = [l, c, i]))))
  if (!at) return move === 'down' ? (grid.flat(2)[0] ?? null) : null
  const [l, c, i] = at as [number, number, number]
  const step = move === 'down' || move === 'right' ? 1 : -1
  if (move === 'left' || move === 'right') {
    for (let col = c + step; col >= 0 && col < grid[l]!.length; col += step) {
      const cards = grid[l]![col]!
      if (cards.length) return cards[Math.min(i, cards.length - 1)]!
    }
    return from
  }
  const next = grid[l]![c]![i + step]
  if (next) return next
  for (let lane = l + step; lane >= 0 && lane < grid.length; lane += step) {
    const cards = grid[lane]![c]!
    if (cards.length) return cards[step > 0 ? 0 : cards.length - 1]!
  }
  return from
}
