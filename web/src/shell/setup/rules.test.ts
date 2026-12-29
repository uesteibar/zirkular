import { describe, expect, it } from 'vitest'
import { boardOf, list } from './parity'
import { after, at, isSetUp, read, rows, step, type Opens, type Row } from './rules'

const { reader, address, cases, moves, who } = list
const NOW = 75_000

const opens = (to?: Opens) => (to ? ('id' in to ? `${to.what}:${to.id}` : to.what) : undefined)
const said = ({ state, text, detail, copy, opens: to }: Row) => JSON.parse(JSON.stringify({ state, text, detail, copy, opens: opens(to) }))

describe('the first steps of a new workspace', () => {
  it.each(cases)('$name', ({ way, board, now = NOW, step: where, rows: words, after: last }) => {
    const s = read(boardOf(board), { me: reader, way: way || null, now, address })
    expect(at(s)).toBe(where)
    expect(rows(s).map(said)).toEqual(words)
    if (last) expect(after(s)).toBe(last)
  })
})

describe('the two moves of the app', () => {
  it.each(moves)('$name', ({ way = 'agent', board, last, held, folded, fold, opensBoard }) => {
    const s = read(boardOf(board), { me: reader, way, now: NOW, held, address })
    expect(step(s, { last, folded })).toMatchObject({ fold, board: opensBoard })
  })
})

describe('who the steps are for', () => {
  it.each(who)('$name', ({ board, owner, began, mark, set_up }) => {
    expect(isSetUp(boardOf(board), { me: reader, owner, began, mark })).toBe(set_up)
  })
})
