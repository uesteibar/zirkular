import { describe, expect, it } from 'vitest'
import type { LogEvent } from '../replica/types'
import { activityItems } from './activity'

let seq = 0
const ev = (kind: string, payload: object, actor = 'u1'): LogEvent => ({
  seq: ++seq,
  at: 1_000 * seq,
  actor,
  kind,
  issue_key: 'ZIR-1',
  payload,
})

describe('activityItems', () => {
  it('turns one update into one line per change, in write order', () => {
    const items = activityItems(
      [ev('issue.updated', { status: { from: 'todo', to: 'done' }, assignee: { from: null, to: 'a1' } })],
      'oldest',
    )
    expect(items.map((i) => i.kind === 'line' && i.change.t)).toEqual(['status', 'assign'])
  })

  it('says which labels were added and which removed', () => {
    const items = activityItems([ev('issue.updated', { labels: { from: ['a', 'b'], to: ['b', 'c'] } })], 'oldest')
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'label', label: 'c', removed: false },
      { t: 'label', label: 'a', removed: true },
    ])
  })

  it('keeps comments and requests as cards and leaves answers to the request card', () => {
    const items = activityItems(
      [
        ev('comment.created', { id: 'c1', body: 'hi', mentions: [] }),
        ev('request.created', { id: 'r1', to: 'u1', type: 'approval', title: 't', body: '', options: [] }),
        ev('request.answered', { id: 'r1', kind: 'approve' }),
      ],
      'oldest',
    )
    expect(items.map((i) => i.kind)).toEqual(['comment', 'request'])
  })

  it('reads paused and resumed as lines', () => {
    const items = activityItems([ev('issue.paused', {}), ev('issue.resumed', {})], 'oldest')
    expect(items.map((i) => i.kind === 'line' && i.change.t)).toEqual(['paused', 'resumed'])
  })

  it('reverses everything, changes inside one update included, when newest comes first', () => {
    const events = [
      ev('issue.created', { title: 'x' }),
      ev('issue.updated', { status: { from: 'todo', to: 'done' }, assignee: { from: null, to: 'a1' } }),
    ]
    const labels = (order: 'newest' | 'oldest') =>
      activityItems(events, order).map((i) => (i.kind === 'line' ? i.change.t : i.kind))
    expect(labels('oldest')).toEqual(['created', 'status', 'assign'])
    expect(labels('newest')).toEqual(['assign', 'status', 'created'])
  })

  it('ignores events that are not activity', () => {
    expect(activityItems([ev('issue.ranked', { rank: 'V' })], 'oldest')).toEqual([])
  })
})

describe('text edits in the activity', () => {
  it('keeps the text a title or description had before the edit', () => {
    const items = activityItems(
      [ev('issue.updated', { title: { from: 'Old', to: 'New' }, description: { from: 'Was', to: 'Is' } })],
      'oldest',
    )
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'title', from: 'Old' },
      { t: 'description', from: 'Was' },
    ])
  })

  it('shows saves made while typing as one line that remembers the text before the first', () => {
    const items = activityItems(
      [
        ev('issue.updated', { description: { from: 'Was', to: 'Wa' } }),
        ev('issue.updated', { description: { from: 'Wa', to: 'Is' } }),
      ],
      'oldest',
    )
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([{ t: 'description', from: 'Was' }])
  })
})

describe('claims in the activity', () => {
  const claimed = (member: string, session: string, label: string | null = null) =>
    ev('issue.claimed', { member, session, label, expires_at: 0 }, member)
  const changes = (events: LogEvent[]) =>
    activityItems(events, 'oldest').map((i) => (i.kind === 'line' ? i.change : i.kind))

  it('shows the first claim and a release, and hides renewals by the same session', () => {
    expect(
      changes([claimed('a1', 's1', 'PM chat'), claimed('a1', 's1'), claimed('a1', 's1'), ev('issue.released', { member: 'a1', reason: 'released' }, 'a1')]),
    ).toEqual([{ t: 'claimed', session: 's1', label: 'PM chat' }, { t: 'released' }])
  })

  it('shows a claim again when the session or the member changes, or after a release', () => {
    expect(
      changes([
        claimed('a1', 's1'),
        claimed('a1', 's2', 'Review'),
        claimed('a2', 's2'),
        ev('issue.released', { member: 'a2', reason: 'done' }, 'a2'),
        claimed('a2', 's2'),
      ]),
    ).toEqual([
      { t: 'claimed', session: 's1', label: null },
      { t: 'claimed', session: 's2', label: 'Review' },
      { t: 'claimed', session: 's2', label: null },
      { t: 'released' },
      { t: 'claimed', session: 's2', label: null },
    ])
  })
})
