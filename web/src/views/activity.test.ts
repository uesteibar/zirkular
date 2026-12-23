import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import type { AgentRequest, LogEvent } from '../replica/types'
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

  it('tells the creation of a recurring copy apart: nobody made it by hand', () => {
    const items = activityItems([ev('issue.created', {}), ev('issue.created', { recurrence_id: 'rc1' })])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([{ t: 'created' }, { t: 'createdByRecurrence' }])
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
      { t: 'due', from: null, to: { day: '2026-12-20', time: null } },
      { t: 'due', from: { day: '2026-12-20', time: null }, to: null },
    ])
  })

  describe('a due time', () => {
    const home = process.env.TZ
    beforeEach(() => {
      process.env.TZ = 'America/New_York'
    })
    afterEach(() => {
      if (home === undefined) delete process.env.TZ
      else process.env.TZ = home
    })
    const AT = Date.parse('2026-12-24T01:30:00Z') // Dec 24, 02:30 in Madrid; Dec 23, 20:30 here
    const HERE = { day: '2026-12-23', time: '20:30' }
    const MADRID = 'Europe/Madrid'
    const changes = (payload: Record<string, unknown>) => activityItems([ev('issue.updated', payload)]).map((i) => i.kind === 'line' && i.change)

    it('is told once, in the local day and time of the reader', () => {
      expect(changes({ due_date: { from: null, to: '2026-12-24' }, due_time: { from: null, to: '02:30' }, due_tz: { from: null, to: MADRID }, due_at: { from: null, to: AT } })).toEqual([{ t: 'due', from: null, to: HERE }])
      expect(changes({ due_date: { from: '2026-12-24', to: null }, due_time: { from: '02:30', to: null }, due_tz: { from: MADRID, to: null }, due_at: { from: AT, to: null } })).toEqual([{ t: 'due', from: HERE, to: null }])
    })

    it('changed alone is a change of the due date', () => {
      expect(changes({ due_time: { from: '02:30', to: '03:30' }, due_at: { from: AT, to: AT + 3_600_000 } })).toEqual([{ t: 'due', from: HERE, to: { day: '2026-12-23', time: '21:30' } }])
    })

    it('put on or taken off a day that stays names that day, though the event does not carry it', () => {
      const day = { day: '2026-12-24', time: null }
      expect(changes({ due_time: { from: null, to: '02:30' }, due_tz: { from: null, to: MADRID }, due_at: { from: null, to: AT } })).toEqual([{ t: 'due', from: day, to: HERE }])
      expect(changes({ due_time: { from: '02:30', to: null }, due_tz: { from: MADRID, to: null }, due_at: { from: AT, to: null } })).toEqual([{ t: 'due', from: HERE, to: day }])
    })

    it('put on a day in a zone this browser does not know names the day of the reader', () => {
      const day = { day: '2026-12-23', time: null }
      expect(changes({ due_time: { from: null, to: '02:30' }, due_tz: { from: null, to: 'Mars/Olympus' }, due_at: { from: null, to: AT } })).toEqual([{ t: 'due', from: day, to: HERE }])
    })

    it('written again for the same moment in another zone says nothing', () => {
      expect(changes({ due_date: { from: '2026-12-24', to: '2026-12-23' }, due_time: { from: '02:30', to: '20:30' }, due_tz: { from: MADRID, to: 'America/New_York' } })).toEqual([])
    })
  })

  it('reads a complexity as set, changed or removed', () => {
    const items = activityItems([
      ev('issue.updated', { complexity: { from: null, to: 'mid' } }),
      ev('issue.updated', { complexity: { from: 'mid', to: 'deep' } }),
      ev('issue.updated', { complexity: { from: 'deep', to: null } }),
    ])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'complexity', from: null, to: 'mid' },
      { t: 'complexity', from: 'mid', to: 'deep' },
      { t: 'complexity', from: 'deep', to: null },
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

  it('reads an Undo of a move as that, not as a delete taken back', () => {
    const slice = { issue: {}, comments: [], requests: [], links: [], mentions: [] }
    const items = activityItems([
      ev('issue.deleted', { key: 'ZIR-1', title: 't', project_id: 'p1', moved: true }),
      ev('issue.restored', slice),
      ev('issue.deleted', { key: 'ZIR-1', title: 't', project_id: 'p1' }),
      ev('issue.restored', slice),
    ])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([{ t: 'moveUndone' }, { t: 'restored' }])
  })

  it('reads a move as one line that says which key the issue had', () => {
    const items = activityItems([ev('issue.moved', { from: 'ZIR-31', root: 'ZIR-31' })])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([{ t: 'moved', from: 'ZIR-31' }])
  })

  it('ignores events that are not activity', () => {
    expect(activityItems([ev('issue.ranked', { rank: 'V' })])).toEqual([])
  })
})

describe('text edits in the activity', () => {
  it('keeps the old title, and the description before and after the edit', () => {
    const items = activityItems(
      [ev('issue.updated', { title: { from: 'Old', to: 'New' }, description: { from: 'Was', to: 'Is' } })])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([
      { t: 'title', from: 'Old' },
      { t: 'description', from: 'Was', to: 'Is' },
    ])
  })

  it('shows saves made while typing as one line that remembers the text before the first and after the last', () => {
    const items = activityItems(
      [
        ev('issue.updated', { description: { from: 'Was', to: 'Wa' } }),
        ev('issue.updated', { description: { from: 'Wa', to: 'Is' } }),
      ])
    expect(items.map((i) => i.kind === 'line' && i.change)).toEqual([{ t: 'description', from: 'Was', to: 'Is' }])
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
      ev('file.added', file('a_1', 'spec.pdf')),
      ev('file.removed', file('a_1', 'spec.pdf')),
      ev('file.restored', file('a_1', 'spec.pdf')),
    ])
    expect(lines(items)).toEqual([
      { t: 'file', name: 'spec.pdf', id: 'a_1', how: 'added' },
      { t: 'file', name: 'spec.pdf', id: 'a_1', how: 'removed' },
      { t: 'file', name: 'spec.pdf', id: 'a_1', how: 'restored' },
    ])
  })

  it('leaves out the attaching of a file that a comment carries: the comment shows it', () => {
    const items = activityItems([
      ev('file.added', file('a_1', 'shot.png')),
      ev('file.added', file('a_2', 'spec.pdf')),
      ev('comment.created', { id: 'c_1', body: 'see', attachments: ['a_1'] }),
    ])
    expect(lines(items)).toEqual([{ t: 'file', name: 'spec.pdf', id: 'a_2', how: 'added' }, 'comment'])
  })

  it('still tells that a file of a comment was removed', () => {
    const items = activityItems([
      ev('file.added', file('a_1', 'shot.png')),
      ev('comment.created', { id: 'c_1', body: 'see', attachments: ['a_1'] }),
      ev('file.removed', file('a_1', 'shot.png')),
    ])
    expect(lines(items)).toEqual(['comment', { t: 'file', name: 'shot.png', id: 'a_1', how: 'removed' }])
  })

  it('leaves out the attaching of a file held for a comment that is not sent yet', () => {
    const items = activityItems(
      [ev('file.added', file('a_1', 'shot.png')), ev('file.added', file('a_2', 'spec.pdf'))],
      undefined,
      new Set(['a_1']),
    )
    expect(lines(items)).toEqual([{ t: 'file', name: 'spec.pdf', id: 'a_2', how: 'added' }])
  })
})

describe('activityItems: bundles of requests', () => {
  const ME = 'me'
  const req = (id: string, created_at: number, over: Partial<AgentRequest> = {}): AgentRequest => ({
    id,
    issue_key: 'ZIR-1',
    from: 'tenex',
    to: ME,
    title: id,
    blocks: [{ type: 'free_text', id: 'free_text' }],
    state: 'pending',
    answer: null,
    created_at,
    ...over,
  })
  const done = (id: string, created_at: number, at: number) => req(id, created_at, { state: 'answered', answer: { words: 'Yes', at, by: ME } })
  const asked = (r: AgentRequest): LogEvent => ({ seq: r.created_at, at: r.created_at, actor: r.from, kind: 'request.created', issue_key: 'ZIR-1', payload: { id: r.id } })
  const said = (at: number): LogEvent => ({ seq: at, at, actor: 'u1', kind: 'comment.created', issue_key: 'ZIR-1', payload: { id: `c${at}`, body: '' } })
  const reopened = (id: string, at: number): LogEvent => ({ seq: at, at, actor: ME, kind: 'request.reopened', issue_key: 'ZIR-1', payload: { id } })
  const byId = (rs: AgentRequest[]) => Object.fromEntries(rs.map((r) => [r.id, r]))
  const shape = (rs: AgentRequest[], history: LogEvent[]) =>
    activityItems(history, 'ZIR-1', undefined, byId(rs)).map((i) => (i.kind === 'bundle' ? i.requestIds : i.kind === 'request' ? i.requestId : i.kind === 'line' ? i.change.t : i.kind))

  it('shows requests open together as one item, at the place of the first one asked', () => {
    const rs = [req('a', 10), req('b', 20), req('c', 30)]
    expect(shape(rs, [said(5), ...rs.map(asked), said(40)])).toEqual(['comment', ['a', 'b', 'c'], 'comment'])
  })

  it('leaves a lone request as a request', () => {
    expect(shape([req('a', 10)], [asked(req('a', 10))])).toEqual(['a'])
  })

  it('keeps every request as it is when it does not know their state', () => {
    expect(activityItems([asked(req('a', 10)), asked(req('b', 20))]).map((i) => i.kind)).toEqual(['request', 'request'])
  })

  it('keeps a request that is not known to the replica as a request', () => {
    const rs = [req('a', 10), req('b', 20)]
    expect(shape([rs[0]!], rs.map(asked))).toEqual(['a', 'b'])
  })

  it('lists the lines of a bundle oldest first, whatever the order of the events', () => {
    const rs = [req('a', 10), req('b', 20)]
    expect(shape(rs, [asked(rs[1]!), asked(rs[0]!)])).toEqual([['a', 'b']])
  })

  it('does not bundle requests for different people', () => {
    const rs = [req('a', 10), req('b', 20, { to: 'other' })]
    expect(shape(rs, rs.map(asked))).toEqual(['a', 'b'])
  })

  it('takes a withdrawn request out of the bundle and leaves it where it was asked', () => {
    const rs = [req('a', 10), req('b', 20, { state: 'withdrawn' }), req('c', 30)]
    expect(shape(rs, rs.map(asked))).toEqual([['a', 'c'], 'b'])
  })

  it('leaves both as requests when the withdrawn one was the second of two', () => {
    const rs = [req('a', 10), req('b', 20, { state: 'withdrawn' })]
    expect(shape(rs, rs.map(asked))).toEqual(['a', 'b'])
  })

  it('keeps a bundle together once all of it is answered', () => {
    const rs = [done('a', 10, 50), done('b', 20, 60)]
    expect(shape(rs, rs.map(asked))).toEqual([['a', 'b']])
  })

  it('does not join requests that were answered before the next one was asked', () => {
    const rs = [done('a', 10, 15), req('b', 20)]
    expect(shape(rs, rs.map(asked))).toEqual(['a', 'b'])
  })

  it('reshapes the bundle from the data when an answered request goes back to pending, and still names it on the reopened line', () => {
    const before = [done('a', 10, 20), done('b', 15, 50), done('c', 30, 60)]
    const history = [...before.map(asked), reopened('c', 70)]
    expect(shape(before, history.slice(0, 3))).toEqual([['a', 'b', 'c']])
    // c is pending again: a was answered before c was asked, so a drops out of the bundle on its own.
    const after = [before[0]!, before[1]!, req('c', 30)]
    const items = activityItems(history, 'ZIR-1', undefined, byId(after))
    expect(items.map((i) => (i.kind === 'bundle' ? i.requestIds : i.kind === 'request' ? i.requestId : i.kind === 'line' ? i.change : i.kind))).toEqual([
      'a',
      ['b', 'c'],
      { t: 'reopened', requestId: 'c' },
    ])
  })

  it('puts a bundle at the time of its first request among the mentions', () => {
    const rs = [req('a', 10), req('b', 20)]
    const items = activityItems(rs.map(asked), 'ZIR-1', undefined, byId(rs))
    const placed = withMentions(items, [{ from: 'ZIR-3', to: 'ZIR-1', comment_id: null, actor: 'u1', at: 15 }]).map((i) => i.kind)
    expect(placed).toEqual(['bundle', 'mention'])
  })
})
