import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { EMPTY_REPLICA, type AgentRequest, type Issue, type LogEvent, type Member, type Project, type Replica } from '../../replica/types'
import type { Way } from './rules'

type Part = { members?: Member[]; projects?: Project[]; issues?: Issue[]; requests?: AgentRequest[]; history?: LogEvent[] }
type Case = { name: string; way: Way | ''; board: string[]; now?: number; step: string; rows: object[]; after?: string }
type Move = { name: string; way?: Way; board: string[]; last: string | null; held?: string; folded: boolean; fold: boolean; opensBoard: boolean }
type Who = { name: string; board: string[]; owner: boolean; began: boolean; mark: string; set_up: boolean }
type List = { reader: string; address: string; parts: Record<string, Part>; cases: Case[]; moves: Move[]; who: Who[] }

/** For tests: the one list of cases, which the Android app is to run too. */
export const list: List = JSON.parse(readFileSync(join(import.meta.dirname, '../../../../android/parity/set-up.json'), 'utf8'))

/** A board, put together from the named parts of the list. */
export function boardOf(names: string[]): Replica {
  const board: Replica = { ...EMPTY_REPLICA, members: {}, projects: {}, issues: {}, requests: {}, history: {} }
  let seq = 0
  for (const name of names) {
    const { members = [], projects = [], issues = [], requests = [], history = [] } = list.parts[name]!
    for (const m of members) board.members[m.id] = { ...m, revoked_at: m.revoked_at ?? null }
    for (const p of projects) board.projects[p.id] = p
    for (const i of issues) board.issues[i.key] = { ...i, number: Number(i.key.split('-')[1]), claim: i.claim ?? null }
    for (const r of requests) board.requests[r.id] = { ...r, answer: r.answer ?? null }
    for (const e of history) (board.history[e.issue_key!] ??= []).push({ ...e, seq: ++seq })
  }
  return board
}
