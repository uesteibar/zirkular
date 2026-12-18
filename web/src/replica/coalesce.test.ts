import { describe, expect, it } from 'vitest'
import { COALESCE_WINDOW_MS, foldTextEdits } from './coalesce'
import type { LogEvent } from './types'

const MIN = 60_000
let seq = 0
const ev = (kind: string, payload: object, at: number, actor = 'u1', issue = 'ZIR-1'): LogEvent => ({ seq: ++seq, at, actor, kind, issue_key: issue, payload })
const edit = (field: string, from: string, to: string, at: number, actor?: string) => ev('issue.updated', { [field]: { from, to } }, at, actor)

describe('foldTextEdits', () => {
  it('reads a run of saves of one field by one member as a single edit, from the first text to the last', () => {
    const run = [edit('description', '', 'He', 0), edit('description', 'He', 'Hey', MIN), edit('description', 'Hey', 'Hey you', 2 * MIN)]
    const [one, ...rest] = foldTextEdits(run)
    expect(rest).toEqual([])
    expect(one!.payload).toEqual({ description: { from: '', to: 'Hey you' } })
    expect(one!.seq).toBe(run[2]!.seq)
    expect(one!.at).toBe(2 * MIN)
  })

  it('keeps edits apart when the pause between two saves is longer than the window', () => {
    const run = [edit('title', 'A', 'B', 0), edit('title', 'B', 'C', COALESCE_WINDOW_MS + 1)]
    expect(foldTextEdits(run)).toHaveLength(2)
  })

  it('counts the window from the previous save, so a long burst of typing stays one edit', () => {
    const step = COALESCE_WINDOW_MS - 1
    const run = [edit('title', 'A', 'B', 0), edit('title', 'B', 'C', step), edit('title', 'C', 'D', 2 * step)]
    expect(foldTextEdits(run)).toHaveLength(1)
  })

  it.each([
    ['another member', () => edit('title', 'B', 'C', MIN, 'u2')],
    ['another field', () => edit('description', 'x', 'y', MIN)],
    ['a multi-field edit', () => ev('issue.updated', { title: { from: 'B', to: 'C' }, status: { from: 'todo', to: 'done' } }, MIN)],
    ['a comment in between', () => ev('comment.created', { body: 'hi' }, MIN)],
  ])('does not fold across %s', (_name, other) => {
    expect(foldTextEdits([edit('title', 'A', 'B', 0), other()])).toHaveLength(2)
  })
})
