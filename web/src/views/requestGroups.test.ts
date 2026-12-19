import { describe, expect, it } from 'vitest'
import type { AgentRequest } from '../replica/types'
import { answerNote, answerSummary, answeredCount, askers, groupId, groupInbox, groupIssueKey, pendingRowCount, splitAnswered } from './requestGroups'

const ME = 'me'
const req = (id: string, issue: string, over: Partial<AgentRequest> = {}): AgentRequest => ({
  id,
  issue_key: issue,
  from: 'tenex',
  to: ME,
  type: 'question',
  title: id,
  body: '',
  options: [],
  state: 'pending',
  answer: null,
  created_at: 1,
  ...over,
})
const answered = (id: string, issue: string, created: number, at: number) =>
  req(id, issue, { state: 'answered', created_at: created, answer: { kind: 'answer', at, by: ME } as AgentRequest['answer'] })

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
  const withAnswer = (a: Partial<NonNullable<AgentRequest['answer']>>, options: AgentRequest['options'] = []) =>
    req('a', 'ZIR-1', { state: 'answered', options, answer: { kind: 'answer', at: 1, by: ME, ...a } })
  it('says what was chosen, approved or written', () => {
    expect(answerSummary(withAnswer({ kind: 'choose', index: 1 }, [{ label: 'A', recommended: false }, { label: 'Only the sidebar', recommended: false }]))).toBe('Only the sidebar')
    expect(answerSummary(withAnswer({ kind: 'approve' }))).toBe('Approved')
    expect(answerSummary(withAnswer({ kind: 'reject' }))).toBe('Rejected')
    expect(answerSummary(withAnswer({ kind: 'answer', text: 'Yes, go' }))).toBe('Yes, go')
  })

  it('shows the first line of a longer written answer', () => {
    expect(answerSummary(withAnswer({ kind: 'answer', text: 'Yes, go\nBut keep the old route for a week.' }))).toBe('Yes, go')
    expect(answerSummary(withAnswer({ kind: 'other', text: 'Only mobile\nfirst' }))).toBe('Only mobile')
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

  it('an answer recorded from elsewhere says where it came from, as its note', () => {
    const r = req('a', 'ZIR-1', { state: 'answered', answer: { kind: 'approve', at: 1, by: 'tenex', via: 'elsewhere', where: 'Unai said yes in chat' } })
    expect(answerNote(r)).toBe('Unai said yes in chat')
  })
})

describe('answerNote', () => {
  const withAnswer = (a: Partial<NonNullable<AgentRequest['answer']>>) =>
    req('a', 'ZIR-1', { state: 'answered', answer: { kind: 'approve', at: 1, by: ME, ...a } })
  it('is the note that came with an approval, a choice or something else', () => {
    expect(answerNote(withAnswer({ kind: 'approve', note: 'Go, but watch the logs\nlater' }))).toBe('Go, but watch the logs')
    expect(answerNote(withAnswer({ kind: 'other', text: 'Mobile first', note: 'Not now' }))).toBe('Not now')
  })
  it('is empty without a note, and for a written answer, which already is the text', () => {
    expect(answerNote(withAnswer({ kind: 'reject' }))).toBe('')
    expect(answerNote(withAnswer({ kind: 'answer', text: 'Yes', note: 'x' }))).toBe('')
  })
})

describe('pendingRowCount', () => {
  it('counts an issue group as one row, as the inbox list shows it', () => {
    const rs = [req('a', 'ZIR-1'), req('b', 'ZIR-1'), req('c', 'ZIR-1'), req('d', 'ZIR-2'), req('e', 'ZIR-3'), req('f', 'ZIR-3'), answered('g', 'ZIR-4', 1, 2)]
    expect(pendingRowCount(rs, ME)).toBe(3)
  })
})

describe('askers', () => {
  it('lists each agent once, in the order they asked', () => {
    expect(askers([req('a', 'ZIR-1', { from: 'x' }), req('b', 'ZIR-1', { from: 'y' }), req('c', 'ZIR-1', { from: 'x' })])).toEqual(['x', 'y'])
  })
})
