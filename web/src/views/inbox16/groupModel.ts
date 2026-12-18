import type { AnswerInput } from '../../replica/actions'
import type { AgentRequest } from '../../replica/types'
import { recommendedFirst } from '../answerOptions'

export const isOpen = (r: AgentRequest) => r.state === 'pending'
export const openOf = (rs: AgentRequest[]) => rs.filter(isOpen)

/** What the pips line says: how many are still open. */
export const openLabel = (rs: AgentRequest[]) => {
  const n = openOf(rs).length
  return n ? `${n} open` : 'All answered'
}

export type Pick = { request: AgentRequest; /** Where the recommended option sits in the request. */ index: number }

/** The open choices that come with a recommendation. Approvals and questions are never part of it. */
export function recommendedPicks(rs: AgentRequest[]): Pick[] {
  return openOf(rs).flatMap((request) => {
    if (request.type !== 'choice') return []
    const index = request.options.findIndex((o) => o.recommended)
    return index < 0 ? [] : [{ request, index }]
  })
}

export const acceptLabel = (n: number) => `Accept ${n} recommended`

/** The next open request after `fromId`, wrapping round. `fromId` itself is skipped, answered yet or not. */
export function nextOpenId(rs: AgentRequest[], fromId: string): string | null {
  const at = rs.findIndex((r) => r.id === fromId)
  const after = [...rs.slice(at + 1), ...rs.slice(0, Math.max(at, 0))]
  return after.find((r) => r.id !== fromId && isOpen(r))?.id ?? null
}

/** The id next to `id` in the given direction, or null past either end (or with nothing to step from, the nearest end). */
export function neighbour(ids: string[], id: string | null, dir: 1 | -1): string | null {
  const at = id === null ? -1 : ids.indexOf(id)
  if (at < 0) return (dir === 1 ? ids[0] : ids[ids.length - 1]) ?? null
  return ids[at + dir] ?? null
}

export type KeyAnswer = { send: AnswerInput } | { focus: true } | null

/** What a number key does to a request: answer it as listed, or go to its field. */
export function answerForKey(r: AgentRequest, n: number): KeyAnswer {
  if (!isOpen(r)) return null
  if (r.type === 'approval') return n === 1 ? { send: { kind: 'approve' } } : n === 2 ? { send: { kind: 'reject' } } : null
  if (r.type === 'question') return n === 1 ? { focus: true } : null
  const shown = recommendedFirst(r.options)[n - 1]
  if (shown) return { send: { kind: 'choose', index: shown.index } }
  return n === r.options.length + 1 ? { focus: true } : null
}
