import { describe, expect, it } from 'vitest'
import type { LogEvent } from '../replica/types'
import { activityItems, withMentions, type ActivityItem } from './activity'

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
      [ev('issue.updated', { status: { from: 'todo', to: 'done' }, assignee: { from: null, to: 'a1' } })])
    expect(items.map((i) => i.kind === 'line' && i.change.t)).toEqual(['status', 'assign'])
  })

  it('says which labels were added and which removed', () => {
    const items = activityItems([ev('issue.updated', { labels: { from: ['a', 'b'], to: ['b', 'c'] } })])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'label', label: 'c', removed: false },
      { t: 'label', label: 'a', removed: true },
    ])
  })

  it('reads a due date as set, changed or removed', () => {
    const items = activityItems([
      ev('issue.updated', { due_date: { from: null, to: '2026-12-20' } }),
      ev('issue.updated', { due_date: { from: '2026-12-20', to: null } }),
    ])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'due', from: null, to: '2026-12-20' },
      { t: 'due', from: '2026-12-20', to: null },
    ])
  })

  it('keeps comments and requests as cards and leaves answers to the request card', () => {
    const items = activityItems(
      [
        ev('comment.created', { id: 'c1', body: 'hi', mentions: [] }),
        ev('request.created', { id: 'r1', to: 'u1', title: 't', blocks: [{ type: 'approval', id: 'approval' }] }),
        ev('request.answered', { id: 'r1', values: { approval: { type: 'approval', approved: true } } }),
      ])
    expect(items.map((i) => i.kind)).toEqual(['comment', 'request'])
  })

  it('reads paused and resumed as lines', () => {
    const items = activityItems([ev('issue.paused', {}), ev('issue.resumed', {})])
    expect(items.map((i) => i.kind === 'line' && i.change.t)).toEqual(['paused', 'resumed'])
  })

  it('reads a delete undone as one restored line, and an answer taken back as a line about its request', () => {
    const items = activityItems([
      ev('issue.deleted', { key: 'ZIR-1', title: 't', project_id: 'p1' }),
      ev('issue.restored', { issue: {}, comments: [], requests: [], links: [], mentions: [] }),
      ev('request.reopened', { id: 'r1' }),
    ])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([{ t: 'restored' }, { t: 'reopened', requestId: 'r1' }])
  })

  it('ignores events that are not activity', () => {
    expect(activityItems([ev('issue.ranked', { rank: 'V' })])).toEqual([])
  })
})

describe('text edits in the activity', () => {
  it('keeps the text a title or description had before the edit', () => {
    const items = activityItems(
      [ev('issue.updated', { title: { from: 'Old', to: 'New' }, description: { from: 'Was', to: 'Is' } })])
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
      ])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([{ t: 'description', from: 'Was' }])
  })
})

describe('claims in the activity', () => {
  const claimed = (member: string, session: string, label: string | null = null) =>
    ev('issue.claimed', { member, session, label, expires_at: 0 }, member)
  const changes = (events: LogEvent[]) =>
    activityItems(events).map((i) => (i.kind === 'line' ? i.change : i.kind))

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

describe('mentions in the activity', () => {
  const comment = (at: number): ActivityItem => ({ kind: 'comment', ev: { seq: at, at, actor: 'u1', kind: 'comment.created', issue_key: 'ZIR-1', payload: { id: `c${at}`, body: '' } } })
  const mention = (at: number, from = 'ZIR-3') => ({ from, to: 'ZIR-1', comment_id: null, actor: 'u2', at })

  it('puts each mention among the events at the time it was written', () => {
    const merged = withMentions([comment(10), comment(90)], [mention(50)])
    expect(merged.map((i) => i.kind)).toEqual(['comment', 'mention', 'comment'])
  })

  it('puts a mention after everything older, and keeps the ones at the end last', () => {
    expect(withMentions([comment(10)], [mention(50), mention(60, 'ZIR-4')]).map((i) => i.kind)).toEqual(['comment', 'mention', 'mention'])
  })
})

describe('link lines', () => {
  const link = (kind: string, removed = false) => ev(removed ? 'issue.unlinked' : 'issue.linked', { kind, from: 'ZIR-1', to: 'ZIR-2' })

  it('has one line for a link added and one for a link removed, relations and sub-issues alike', () => {
    const items = activityItems([link('blocks'), link('parent'), link('relates', true), link('duplicate_of', true)])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'link', kind: 'blocks', to: 'ZIR-2', removed: false },
      { t: 'link', kind: 'parent', to: 'ZIR-2', removed: false },
      { t: 'link', kind: 'relates', to: 'ZIR-2', removed: true },
      { t: 'link', kind: 'duplicate_of', to: 'ZIR-2', removed: true },
    ])
  })

  it('reads a link from the issue it points at, naming the issue it was written from', () => {
    const items = activityItems([link('parent'), link('blocks', true)], 'ZIR-2')
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'link', kind: 'parent', to: 'ZIR-1', removed: false, incoming: true },
      { t: 'link', kind: 'blocks', to: 'ZIR-1', removed: true, incoming: true },
    ])
  })
})

describe('files in the activity', () => {
  const file = (id: string, name: string) => ({ id, name, issue_key: 'ZIR-1', size: 1, type: 'application/pdf', sha256: 'x', by: 'u1', at: 1 })
  const lines = (items: ActivityItem[]) => items.map((i) => (i.kind === 'line' ? i.change : i.kind))

  it('says who attached, removed and restored a file, by its name', () => {
    const items = activityItems([
      ev('attachment.added', file('a_1', 'spec.pdf')),
      ev('attachment.removed', file('a_1', 'spec.pdf')),
      ev('attachment.restored', file('a_1', 'spec.pdf')),
    ])
    expect(lines(items)).toEqual([
      { t: 'file', name: 'spec.pdf', id: 'a_1', how: 'added' },
      { t: 'file', name: 'spec.pdf', id: 'a_1', how: 'removed' },
      { t: 'file', name: 'spec.pdf', id: 'a_1', how: 'restored' },
    ])
  })

  it('leaves out the attaching of a file that a comment carries: the comment shows it', () => {
    const items = activityItems([
      ev('attachment.added', file('a_1', 'shot.png')),
      ev('attachment.added', file('a_2', 'spec.pdf')),
      ev('comment.created', { id: 'c_1', body: 'see', attachments: ['a_1'] }),
    ])
    expect(lines(items)).toEqual([{ t: 'file', name: 'spec.pdf', id: 'a_2', how: 'added' }, 'comment'])
  })

  it('still tells that a file of a comment was removed', () => {
    const items = activityItems([
      ev('attachment.added', file('a_1', 'shot.png')),
      ev('comment.created', { id: 'c_1', body: 'see', attachments: ['a_1'] }),
      ev('attachment.removed', file('a_1', 'shot.png')),
    ])
    expect(lines(items)).toEqual(['comment', { t: 'file', name: 'shot.png', id: 'a_1', how: 'removed' }])
  })

  it('leaves out the attaching of a file held for a comment that is not sent yet', () => {
    const items = activityItems(
      [ev('attachment.added', file('a_1', 'shot.png')), ev('attachment.added', file('a_2', 'spec.pdf'))],
      undefined,
      new Set(['a_1']),
    )
    expect(lines(items)).toEqual([{ t: 'file', name: 'spec.pdf', id: 'a_2', how: 'added' }])
  })
})
