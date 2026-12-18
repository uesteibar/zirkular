import { describe, expect, it } from 'vitest'
import type { AgentRequest } from '../replica/types'
import { answerSummary, answeredCount, askers, groupId, groupInbox, groupIssueKey, previewTitles } from './requestGroups'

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
const none: ReadonlySet<string> = new Set()

describe('groupInbox', () => {
  it('keeps one pending request on an issue as a plain row', () => {
    const { pending } = groupInbox([req('a', 'ZIR-1')], ME, none)
    expect(pending).toEqual([{ kind: 'one', id: 'a', request: expect.objectContaining({ id: 'a' }) }])
  })

  it('groups two or more pending requests on one issue, in the order they were asked', () => {
    const { pending } = groupInbox([req('b', 'ZIR-1', { created_at: 2 }), req('a', 'ZIR-1', { created_at: 1 })], ME, none)
    expect(pending).toHaveLength(1)
    expect(pending[0]).toMatchObject({ kind: 'group', id: groupId('ZIR-1'), issue_key: 'ZIR-1' })
    expect(pending[0]!.kind === 'group' && pending[0]!.requests.map((r) => r.id)).toEqual(['a', 'b'])
  })

  it('ignores requests for other people and groups per issue', () => {
    const { pending } = groupInbox(
      [req('a', 'ZIR-1'), req('b', 'ZIR-1', { to: 'someone' }), req('c', 'ZIR-2'), req('d', 'ZIR-2')],
      ME,
      none,
    )
    expect(pending.map((e) => e.id)).toEqual(['a', groupId('ZIR-2')])
  })

  it('keeps a group together while its answered members are remembered, even down to one pending', () => {
    const rs = [answered('a', 'ZIR-1', 1, 10), req('b', 'ZIR-1', { created_at: 2 })]
    const { pending, answered: done } = groupInbox(rs, ME, new Set(['a', 'b']))
    expect(pending).toHaveLength(1)
    expect(pending[0]).toMatchObject({ kind: 'group' })
    expect(done).toEqual([])
  })

  it('moves a group to answered once every member is answered, as one row', () => {
    const rs = [answered('a', 'ZIR-1', 1, 10), answered('b', 'ZIR-1', 2, 12), answered('z', 'ZIR-3', 1, 5)]
    const { pending, answered: done } = groupInbox(rs, ME, new Set(['a', 'b']))
    expect(pending).toEqual([])
    expect(done.map((e) => e.id)).toEqual(['z', groupId('ZIR-1')])
  })

  it('does not group requests that were never seen as a group once they are answered', () => {
    const { answered: done } = groupInbox([answered('a', 'ZIR-1', 1, 10), answered('b', 'ZIR-1', 2, 12)], ME, none)
    expect(done.map((e) => e.id)).toEqual(['a', 'b'])
  })
})

describe('group ids', () => {
  it('round-trips the issue key', () => {
    expect(groupIssueKey(groupId('ZIR-15'))).toBe('ZIR-15')
    expect(groupIssueKey('some-request-id')).toBeNull()
  })
})

describe('previewTitles', () => {
  it('shows the first two titles and counts the rest', () => {
    const rs = ['a', 'b', 'c', 'd'].map((id) => req(id, 'ZIR-1'))
    expect(previewTitles(rs)).toEqual({ titles: ['a', 'b'], more: 2 })
    expect(previewTitles(rs.slice(0, 2))).toEqual({ titles: ['a', 'b'], more: 0 })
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
})

describe('askers', () => {
  it('lists each agent once, in the order they asked', () => {
    expect(askers([req('a', 'ZIR-1', { from: 'x' }), req('b', 'ZIR-1', { from: 'y' }), req('c', 'ZIR-1', { from: 'x' })])).toEqual(['x', 'y'])
  })
})
