import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import type { AgentRequest } from '../replica/types'
import { answerNote, answerSummary, answeredCount, askers, bundlesOf, entryFor, groupId, groupInbox, groupIssueKey, pendingRequestCount, pendingRequests, splitAnswered, waitingBanners } from './requestGroups'
import { narrow, offeredProjects } from './scope/scope'

const ME = 'me'
const req = (id: string, issue: string, over: Partial<AgentRequest> = {}): AgentRequest => ({
  id,
  issue_key: issue,
  from: 'tenex',
  to: ME,
  title: id,
  blocks: [{ type: 'free_text', id: 'free_text' }],
  state: 'pending',
  answer: null,
  created_at: 1,
  ...over,
})
const answered = (id: string, issue: string, created: number, at: number) =>
  req(id, issue, { state: 'answered', created_at: created, answer: { words: 'Yes', at, by: ME } })

describe('groupInbox', () => {
  it('keeps one pending request on an issue as a plain row', () => {
    const { pending } = groupInbox([req('a', 'ZIR-1')], ME)
    expect(pending).toEqual([{ kind: 'one', id: 'a', request: expect.objectContaining({ id: 'a' }) }])
  })

  it('groups two or more pending requests on one issue, in the order they were asked', () => {
    const { pending } = groupInbox([req('b', 'ZIR-1', { created_at: 2 }), req('a', 'ZIR-1', { created_at: 1 })], ME)
    expect(pending).toHaveLength(1)
    expect(pending[0]).toMatchObject({ kind: 'group', id: groupId('ZIR-1'), issue_key: 'ZIR-1' })
    expect(pending[0]!.kind === 'group' && pending[0]!.requests.map((r) => r.id)).toEqual(['a', 'b'])
  })

  it('ignores requests for other people and groups per issue', () => {
    const { pending } = groupInbox(
      [req('a', 'ZIR-1'), req('b', 'ZIR-1', { to: 'someone' }), req('c', 'ZIR-2'), req('d', 'ZIR-2')],
      ME,
    )
    expect(pending.map((e) => e.id)).toEqual(['a', groupId('ZIR-2')])
  })

  it('keeps a group together as members are answered, down to one pending', () => {
    const rs = [answered('a', 'ZIR-1', 1, 10), req('b', 'ZIR-1', { created_at: 2 })]
    const { pending, answered: done } = groupInbox(rs, ME)
    expect(pending).toHaveLength(1)
    expect(pending[0]).toMatchObject({ kind: 'group' })
    expect(pending[0]!.kind === 'group' && pending[0]!.requests.map((r) => r.id)).toEqual(['a', 'b'])
    expect(done).toEqual([])
  })

  it('leaves out requests answered before the oldest pending one was asked', () => {
    const rs = [answered('old', 'ZIR-1', 1, 3), answered('a', 'ZIR-1', 4, 10), req('b', 'ZIR-1', { created_at: 5 }), req('c', 'ZIR-1', { created_at: 6 })]
    const { pending, answered: done } = groupInbox(rs, ME)
    expect(pending[0]!.kind === 'group' && pending[0]!.requests.map((r) => r.id)).toEqual(['a', 'b', 'c'])
    expect(done.map((e) => e.id)).toEqual(['old'])
  })

  it('leaves out an older answer that only overlapped another answered member', () => {
    const rs = [answered('y', 'ZIR-1', 1, 6), answered('x', 'ZIR-1', 5, 12), req('p', 'ZIR-1', { created_at: 8 }), req('q', 'ZIR-1', { created_at: 9 })]
    const { pending, answered: done } = groupInbox(rs, ME)
    expect(pending[0]!.kind === 'group' && pending[0]!.requests.map((r) => r.id)).toEqual(['x', 'p', 'q'])
    expect(done.map((e) => e.id)).toEqual(['y'])
  })

  it('moves a group to answered once every member is answered, as one row, with no memory needed', () => {
    const rs = [answered('a', 'ZIR-1', 1, 10), answered('b', 'ZIR-1', 2, 12), answered('z', 'ZIR-3', 1, 5)]
    const { pending, answered: done } = groupInbox(rs, ME)
    expect(pending).toEqual([])
    expect(done.map((e) => e.id)).toEqual([groupId('ZIR-1'), 'z'])
    expect(done[0]!.kind === 'group' && done[0]!.requests.map((r) => r.id)).toEqual(['a', 'b'])
  })

  it('keeps answered requests asked one after the other as separate rows', () => {
    const { answered: done } = groupInbox([answered('a', 'ZIR-1', 1, 10), answered('b', 'ZIR-1', 11, 12)], ME)
    expect(done.map((e) => e.id)).toEqual(['b', 'a'])
  })
})

/** The order of the pending rows, held to the same cases as the Android app (`android/parity/inbox-order.json`). */
type InboxOrderCases = { cases: { name: string; requests: { id: string; issue_key: string; created_at: number }[]; order: string[] }[] }
const orderCases = (JSON.parse(readFileSync(fileURLToPath(new URL('../../../android/parity/inbox-order.json', import.meta.url)), 'utf8')) as InboxOrderCases).cases

describe('the order of the pending rows, shared with Android', () => {
  for (const c of orderCases) {
    it(c.name, () => {
      const { pending } = groupInbox(c.requests.map((r) => req(r.id, r.issue_key, { created_at: r.created_at })), ME)
      expect(pending.map((e) => e.id)).toEqual(c.order)
    })
  }
})

describe('splitAnswered', () => {
  it('keeps answers less than a day old recent and puts the rest in older, newest first', () => {
    const now = 10 * 24 * 60 * 60 * 1000
    const hour = 60 * 60 * 1000
    const rs = [
      answered('new', 'ZIR-1', 1, now - hour),
      answered('edge', 'ZIR-2', 1, now - 24 * hour),
      answered('old', 'ZIR-3', 1, now - 25 * hour),
      answered('a', 'ZIR-4', 1, now - 30 * hour),
      answered('b', 'ZIR-4', 2, now - 2 * hour),
    ]
    const { answered: done } = groupInbox(rs, ME)
    const { recent, older } = splitAnswered(done, now)
    expect(recent.map((e) => e.id)).toEqual(['new', groupId('ZIR-4')])
    expect(older.map((e) => e.id)).toEqual(['edge', 'old'])
  })
})

describe('older groups', () => {
  it('gives an older group of the same issue its own id, so rows stay distinct', () => {
    const rs = [answered('a', 'ZIR-1', 1, 4), answered('b', 'ZIR-1', 2, 5), req('c', 'ZIR-1', { created_at: 8 }), req('d', 'ZIR-1', { created_at: 9 })]
    const { pending, answered: done } = groupInbox(rs, ME)
    expect(pending.map((e) => e.id)).toEqual([groupId('ZIR-1')])
    expect(done.map((e) => e.id)).toEqual([groupId('ZIR-1', 'a')])
    expect(groupIssueKey(done[0]!.id)).toBe('ZIR-1')
  })
})

describe('group ids', () => {
  it('round-trips the issue key', () => {
    expect(groupIssueKey(groupId('ZIR-15'))).toBe('ZIR-15')
    expect(groupIssueKey('some-request-id')).toBeNull()
  })
})

describe('answeredCount', () => {
  it('counts the answered members', () => {
    expect(answeredCount([answered('a', 'ZIR-1', 1, 2), req('b', 'ZIR-1')])).toBe(1)
  })
})

describe('answerSummary', () => {
  const pick: AgentRequest['blocks'] = [{ type: 'choice', id: 'pick', options: [{ id: '1', label: 'A' }, { id: '2', label: 'Only the sidebar' }] }]
  const withAnswer = (a: Omit<NonNullable<AgentRequest['answer']>, 'at' | 'by'>, blocks?: AgentRequest['blocks']) =>
    req('a', 'ZIR-1', { state: 'answered', ...(blocks ? { blocks } : {}), answer: { at: 1, by: ME, ...a } })
  it('says what was chosen, approved or written', () => {
    expect(answerSummary(withAnswer({ values: { pick: { type: 'choice', option: '2', label: 'Only the sidebar' } } }, pick))).toBe('Only the sidebar')
    expect(answerSummary(withAnswer({ values: { approval: { type: 'approval', approved: true } } }, [{ type: 'approval', id: 'approval' }]))).toBe('Approved')
    expect(answerSummary(withAnswer({ values: { approval: { type: 'approval', approved: false } } }, [{ type: 'approval', id: 'approval' }]))).toBe('Rejected')
    expect(answerSummary(withAnswer({ values: { free_text: { type: 'free_text', text: 'Yes, go' } } }))).toBe('Yes, go')
  })

  it('shows the first line of a longer written answer', () => {
    expect(answerSummary(withAnswer({ values: { free_text: { type: 'free_text', text: 'Yes, go\nBut keep the old route for a week.' } } }))).toBe('Yes, go')
    expect(answerSummary(withAnswer({ words: 'Only mobile\nfirst' }, pick))).toBe('Only mobile')
  })
})

describe('requests the asker closed', () => {
  it('a withdrawn request is not an inbox row and does not hold a group together', () => {
    const withdrawn = req('w', 'ZIR-1', { state: 'withdrawn', created_at: 1, withdrawal: { at: 5, by: 'tenex' } })
    const { pending, answered: done } = groupInbox([withdrawn, req('p', 'ZIR-1', { created_at: 2 })], ME)
    expect(pending).toEqual([{ kind: 'one', id: 'p', request: expect.objectContaining({ id: 'p' }) }])
    expect(done).toEqual([])
    expect(groupInbox([withdrawn], ME)).toEqual({ pending: [], answered: [] })
  })

  it('a link to a withdrawn request still opens it, alone, so it can say it was withdrawn', () => {
    const withdrawn = req('w', 'ZIR-1', { state: 'withdrawn', created_at: 1, withdrawal: { at: 5, by: 'tenex' } })
    const all = [withdrawn, req('p', 'ZIR-1', { created_at: 2 }), req('q', 'ZIR-1', { created_at: 3 })]
    const { pending, answered: done } = groupInbox(all, ME)
    const byId = Object.fromEntries(all.map((r) => [r.id, r]))
    expect(entryFor('w', [...pending, ...done], byId, ME)).toEqual({ kind: 'one', id: 'w', request: withdrawn })
    expect(entryFor('q', [...pending, ...done], byId, ME)).toBe(pending[0])
    expect(entryFor('w', [], { w: { ...withdrawn, to: 'someone-else' } }, ME)).toBeUndefined()
    expect(entryFor('nope', [], byId, ME)).toBeUndefined()
  })

  it('an answer recorded from elsewhere says where it came from, as its note', () => {
    const r = req('a', 'ZIR-1', { state: 'answered', answer: { values: { approval: { type: 'approval', approved: true } }, at: 1, by: 'tenex', via: 'elsewhere', where: 'Unai said yes in chat' } })
    expect(answerNote(r)).toBe('Unai said yes in chat')
  })
})

describe('answerNote', () => {
  const approval: AgentRequest['blocks'] = [{ type: 'approval', id: 'approval' }]
  const withAnswer = (a: Omit<NonNullable<AgentRequest['answer']>, 'at' | 'by'>) =>
    req('a', 'ZIR-1', { state: 'answered', blocks: approval, answer: { at: 1, by: ME, ...a } })
  it('is the note that came with an approval', () => {
    expect(answerNote(withAnswer({ values: { approval: { type: 'approval', approved: true, note: 'Go, but watch the logs\nlater' } } }))).toBe('Go, but watch the logs')
  })
  it('is empty without a note, and for own words, which already are the answer', () => {
    expect(answerNote(withAnswer({ values: { approval: { type: 'approval', approved: false } } }))).toBe('')
    expect(answerNote(withAnswer({ words: 'Yes' }))).toBe('')
  })
})

describe('pendingRequests', () => {
  it('is what every number of pending decisions counts: each request to me, those of one group each', () => {
    const rs = [req('a', 'ZIR-1'), req('b', 'ZIR-1'), answered('old', 'ZIR-1', 1, 2), req('c', 'ZIR-2'), req('d', 'ZIR-2', { to: 'someone-else' })]
    const waiting = pendingRequests(rs, ME)
    const projectOf = (r: AgentRequest) => (r.issue_key === 'ZIR-1' ? 'one' : 'two')
    expect(pendingRequestCount(rs, ME)).toBe(3)
    expect(offeredProjects(['one', 'two'], waiting, projectOf)).toEqual([{ id: 'one', count: 2 }, { id: 'two', count: 1 }])
    expect(narrow(waiting, projectOf, new Set(['two'])).hidden).toBe(2)
  })
})

describe('askers', () => {
  it('lists each agent once, in the order they asked', () => {
    expect(askers([req('a', 'ZIR-1', { from: 'x' }), req('b', 'ZIR-1', { from: 'y' }), req('c', 'ZIR-1', { from: 'x' })])).toEqual(['x', 'y'])
  })
})

describe('bundlesOf', () => {
  const ids = (bundles: AgentRequest[][]) => bundles.map((b) => b.map((r) => r.id))

  it('is what the inbox calls a group: requests of one issue that were open together, in the order asked', () => {
    const rs = [req('b', 'ZIR-1', { created_at: 2 }), req('a', 'ZIR-1', { created_at: 1 }), answered('old', 'ZIR-1', 0, 0)]
    expect(ids(bundlesOf(rs))).toEqual([['a', 'b']])
  })

  it('leaves a request that was open on its own out', () => {
    expect(bundlesOf([req('a', 'ZIR-1')])).toEqual([])
  })

  it('never joins requests for different people', () => {
    expect(bundlesOf([req('a', 'ZIR-1'), req('b', 'ZIR-1', { to: 'ane' })])).toEqual([])
  })

  it('joins requests of different askers to the same person', () => {
    expect(ids(bundlesOf([req('a', 'ZIR-1'), req('b', 'ZIR-1', { from: 'forge', created_at: 2 })]))).toEqual([['a', 'b']])
  })

  it('does not count a withdrawn request, nor lets it hold a bundle together', () => {
    const withdrawn = req('w', 'ZIR-1', { state: 'withdrawn', created_at: 2 })
    expect(bundlesOf([req('a', 'ZIR-1'), withdrawn])).toEqual([])
    expect(ids(bundlesOf([req('a', 'ZIR-1'), withdrawn, req('b', 'ZIR-1', { created_at: 3 })]))).toEqual([['a', 'b']])
  })

  it('makes one bundle per time the requests were open together', () => {
    const rs = [answered('a', 'ZIR-1', 1, 4), answered('b', 'ZIR-1', 2, 5), answered('c', 'ZIR-1', 10, 12), answered('d', 'ZIR-1', 11, 13)]
    expect(ids(bundlesOf(rs))).toEqual([['a', 'b'], ['c', 'd']])
  })
})

describe('waitingBanners', () => {
  const summary = (rs: AgentRequest[]) => waitingBanners(rs, ME).map((b) => ({ waiting: b.waiting.map((r) => r.id), answer: b.answer }))

  it('is one banner for a bundle, counting what is still pending, and Answer goes to its first pending request', () => {
    const rs = [answered('a', 'ZIR-1', 1, 5), req('b', 'ZIR-1', { created_at: 2 }), req('c', 'ZIR-1', { created_at: 3 })]
    expect(summary(rs)).toEqual([{ waiting: ['b', 'c'], answer: 'b' }])
  })

  it('keeps a banner of its own for a single pending request', () => {
    expect(summary([req('a', 'ZIR-1')])).toEqual([{ waiting: ['a'], answer: 'a' }])
  })

  it('has none for a bundle that is answered, or one that is asked of somebody else', () => {
    expect(summary([answered('a', 'ZIR-1', 1, 5), answered('b', 'ZIR-1', 2, 6)])).toEqual([])
    expect(summary([req('a', 'ZIR-1', { to: 'ane' }), req('b', 'ZIR-1', { to: 'ane', created_at: 2 })])).toEqual([])
  })

  it('goes back to a single banner when the others of the bundle are withdrawn', () => {
    expect(summary([req('a', 'ZIR-1'), req('w', 'ZIR-1', { state: 'withdrawn', created_at: 2 })])).toEqual([{ waiting: ['a'], answer: 'a' }])
  })

  it('has no banner for a bundle that was answered before a new request came', () => {
    const rs = [answered('a', 'ZIR-1', 1, 5), answered('b', 'ZIR-1', 2, 6), req('s', 'ZIR-1', { created_at: 30 })]
    expect(summary(rs)).toEqual([{ waiting: ['s'], answer: 's' }])
  })
})
