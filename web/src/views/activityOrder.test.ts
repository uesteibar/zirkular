import { describe, expect, it } from 'vitest'
import type { LogEvent } from '../replica/types'
import type { ActivityItem } from './activity'
import { orderedActivity } from './activityOrder'

const comment = (at: number): ActivityItem => ({
  kind: 'comment',
  ev: { seq: at, at, actor: 'u1', kind: 'comment.created', issue_key: 'ZIR-1', payload: {} } as LogEvent,
})
const request = (at: number): ActivityItem => ({ kind: 'request', requestId: 'r1', ev: { seq: at, at, actor: 'u1', kind: 'request.created', issue_key: 'ZIR-1', payload: {} } as LogEvent })
const link = (at: number) => ({ from: 'ZIR-3', to: 'ZIR-1', comment_id: null, actor: 'u1', at })

describe('orderedActivity', () => {
  const kinds = (order: 'newest' | 'oldest') => orderedActivity([comment(10), request(90)], [link(50)], order).map((i) => i.kind)

  it('puts mentions among the events at their time, oldest first', () => {
    expect(kinds('oldest')).toEqual(['comment', 'mention', 'request'])
  })

  it('reverses the whole mix when newest comes first', () => {
    expect(kinds('newest')).toEqual(['request', 'mention', 'comment'])
  })

  it('moves a bundle as one item at its first request\'s time, and keeps its lines oldest first either way', () => {
    const bundle: ActivityItem = { kind: 'bundle', requestIds: ['a', 'b', 'c'], ev: { seq: 40, at: 40, actor: 'u1', kind: 'request.created', issue_key: 'ZIR-1', payload: {} } as LogEvent }
    for (const order of ['oldest', 'newest'] as const) {
      const out = orderedActivity([comment(10), bundle, comment(90)], [link(50)], order)
      const at = out.findIndex((i) => i.kind === 'bundle')
      expect(out.map((i) => i.kind)).toEqual(order === 'oldest' ? ['comment', 'bundle', 'mention', 'comment'] : ['comment', 'mention', 'bundle', 'comment'])
      expect(out[at]).toMatchObject({ requestIds: ['a', 'b', 'c'] })
    }
  })
})
