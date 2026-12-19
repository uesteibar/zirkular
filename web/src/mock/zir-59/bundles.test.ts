import { describe, expect, it } from 'vitest'
import type { ActivityItem } from '../../views/activity'
import type { AgentRequest, LogEvent } from '../../replica/types'
import { foldBundles } from './bundles'

const ME = 'me'
const req = (id: string, at: number, over: Partial<AgentRequest> = {}): AgentRequest => ({
  id,
  issue_key: 'ZIR-1',
  from: 'tenex',
  to: ME,
  title: id,
  blocks: [{ type: 'free_text', id: 'free_text' }],
  state: 'pending',
  answer: null,
  created_at: at,
  ...over,
})
const ev = (at: number): LogEvent => ({ seq: at, at, actor: 'tenex', kind: 'x', issue_key: 'ZIR-1', payload: {} })
const asked = (r: AgentRequest): ActivityItem => ({ kind: 'request', ev: ev(r.created_at), requestId: r.id })
const comment = (at: number): ActivityItem => ({ kind: 'comment', ev: ev(at) })
const byId = (rs: AgentRequest[]) => Object.fromEntries(rs.map((r) => [r.id, r]))
const shape = (items: ReturnType<typeof foldBundles>) => items.map((i) => (i.kind === 'bundle' ? i.requestIds : i.kind === 'request' ? i.requestId : i.kind))

describe('foldBundles', () => {
  it('leaves a lone request as it is', () => {
    const a = req('a', 1)
    expect(shape(foldBundles([comment(0), asked(a)], byId([a])))).toEqual(['comment', 'a'])
  })

  it('puts a bundle where its first request was asked, and takes the others out of the line', () => {
    const [a, b, c] = [req('a', 2), req('b', 3), req('c', 5)]
    const items = [comment(1), asked(a), asked(b), comment(4), asked(c)]
    expect(shape(foldBundles(items, byId([a, b, c])))).toEqual(['comment', ['a', 'b', 'c'], 'comment'])
  })

  it('keeps a withdrawn request between two bundles as its own card', () => {
    const rs = [
      req('a', 1, { state: 'answered', answer: { words: 'ok', at: 4, by: ME } }),
      req('b', 2, { state: 'answered', answer: { words: 'ok', at: 5, by: ME } }),
      req('w', 6, { state: 'withdrawn' }),
      req('c', 10),
      req('d', 11),
    ]
    expect(shape(foldBundles(rs.map(asked), byId(rs)))).toEqual([['a', 'b'], 'w', ['c', 'd']])
  })

  it('keeps requests for different people apart', () => {
    const rs = [req('a', 1), req('b', 2, { to: 'ane' })]
    expect(shape(foldBundles(rs.map(asked), byId(rs)))).toEqual(['a', 'b'])
  })

  it('leaves a request whose data is not here as a plain card', () => {
    expect(shape(foldBundles([{ kind: 'request', ev: ev(1), requestId: 'gone' }], {}))).toEqual(['gone'])
  })
})
