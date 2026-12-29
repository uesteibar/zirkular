import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { EMPTY_REPLICA, type AgentRequest, type Issue, type LogEvent, type Member, type Project, type Replica } from '../../replica/types'
import { after, at, isSetUp, read, rows, step, type Opens, type Row, type Way } from './rules'

type Part = { members?: Member[]; projects?: Project[]; issues?: Issue[]; requests?: AgentRequest[]; history?: LogEvent[] }
type Case = { name: string; way: Way | ''; board: string[]; now?: number; step: string; rows: object[]; after?: string }
type Move = { name: string; way?: Way; board: string[]; last: string | null; held?: string; folded: boolean; fold: boolean; opensBoard: boolean }
type Who = { name: string; board: string[]; owner: boolean; began: boolean; mark: string; set_up: boolean }

/** The one list of cases, which the Android app is to run too. */
const { reader, parts, cases, moves, who }: { reader: string; parts: Record<string, Part>; cases: Case[]; moves: Move[]; who: Who[] } = JSON.parse(
  readFileSync(fileURLToPath(new URL('../../../../android/parity/set-up.json', import.meta.url)), 'utf8'),
)

const NOW = 75_000

export function boardOf(names: string[]): Replica {
  const board: Replica = { ...EMPTY_REPLICA, members: {}, projects: {}, issues: {}, requests: {}, history: {} }
  let seq = 0
  for (const name of names) {
    const { members = [], projects = [], issues = [], requests = [], history = [] } = parts[name]!
    for (const m of members) board.members[m.id] = { ...m, revoked_at: m.revoked_at ?? null }
    for (const p of projects) board.projects[p.id] = p
    for (const i of issues) board.issues[i.key] = { ...i, number: Number(i.key.split('-')[1]), claim: i.claim ?? null }
    for (const r of requests) board.requests[r.id] = { ...r, answer: r.answer ?? null }
    for (const e of history) (board.history[e.issue_key!] ??= []).push({ ...e, seq: ++seq })
  }
  return board
}

const opens = (to?: Opens) => (to ? ('id' in to ? `${to.what}:${to.id}` : to.what) : undefined)
const said = ({ state, text, detail, copy, opens: to }: Row) => JSON.parse(JSON.stringify({ state, text, detail, copy, opens: opens(to) }))

describe('the first steps of a new workspace', () => {
  it.each(cases)('$name', ({ way, board, now = NOW, step: where, rows: words, after: last }) => {
    const s = read(boardOf(board), { me: reader, way: way || null, now })
    expect(at(s)).toBe(where)
    expect(rows(s).map(said)).toEqual(words)
    if (last) expect(after(s)).toBe(last)
  })
})

describe('the two moves of the app', () => {
  it.each(moves)('$name', ({ way = 'agent', board, last, held, folded, fold, opensBoard }) => {
    const s = read(boardOf(board), { me: reader, way, now: NOW })
    expect(step(s, { last, folded, held: (id) => id === held })).toMatchObject({ fold, board: opensBoard })
  })
})

describe('who the steps are for', () => {
  it.each(who)('$name', ({ board, owner, began, mark, set_up }) => {
    expect(isSetUp(boardOf(board), { me: reader, owner, began, mark })).toBe(set_up)
  })
})
