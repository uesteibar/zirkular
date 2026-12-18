import { describe, expect, it } from 'vitest'
import type { AgentRequest } from '../../replica/types'
import { acceptLabel, answerForKey, neighbour, nextOpenId, openLabel, recommendedPicks } from './groupModel'

const req = (id: string, over: Partial<AgentRequest> = {}): AgentRequest => ({
  id,
  issue_key: 'ZIR-1',
  from: 'tenex',
  to: 'me',
  type: 'question',
  title: id,
  body: '',
  options: [],
  state: 'pending',
  answer: null,
  created_at: 1,
  ...over,
})
const choice = (id: string, recommended?: number, over: Partial<AgentRequest> = {}) =>
  req(id, {
    type: 'choice',
    options: ['One', 'Two', 'Three'].map((label, i) => ({ label, recommended: i === recommended })),
    ...over,
  })
const done = (r: AgentRequest): AgentRequest => ({ ...r, state: 'answered' })

describe('recommendedPicks', () => {
  it('takes the recommended option of every open choice, and nothing else', () => {
    const rs = [choice('a', 1), choice('b'), req('c'), req('d', { type: 'approval' }), done(choice('e', 0)), choice('f', 2)]
    expect(recommendedPicks(rs).map((p) => [p.request.id, p.index])).toEqual([
      ['a', 1],
      ['f', 2],
    ])
  })
})

describe('acceptLabel', () => {
  it('counts the picks', () => expect(acceptLabel(3)).toBe('Accept 3 recommended'))
  it('says the same for one', () => expect(acceptLabel(1)).toBe('Accept 1 recommended'))
})

describe('openLabel', () => {
  it('counts what is open', () => expect(openLabel([req('a'), done(req('b')), req('c')])).toBe('2 open'))
  it('says so when nothing is', () => expect(openLabel([done(req('a'))])).toBe('All answered'))
})

describe('nextOpenId', () => {
  const rs = [req('a'), done(req('b')), req('c'), req('d')]
  it('goes to the next open request after the one just answered', () => expect(nextOpenId(rs, 'a')).toBe('c'))
  it('wraps to the first open one', () => expect(nextOpenId(rs, 'd')).toBe('a'))
  it('skips the answered request itself even while it still reads as open', () => expect(nextOpenId([req('a'), req('b')], 'b')).toBe('a'))
  it('is null when nothing else is open', () => expect(nextOpenId([done(req('a')), req('b')], 'b')).toBeNull())
})

describe('neighbour', () => {
  const ids = ['a', 'b', 'c']
  it('steps down and up', () => {
    expect(neighbour(ids, 'a', 1)).toBe('b')
    expect(neighbour(ids, 'c', -1)).toBe('b')
  })
  it('is null at either end, so the caller can leave the group', () => {
    expect(neighbour(ids, 'c', 1)).toBeNull()
    expect(neighbour(ids, 'a', -1)).toBeNull()
  })
  it('starts at the nearest end when nothing is active', () => {
    expect(neighbour(ids, null, 1)).toBe('a')
    expect(neighbour(ids, null, -1)).toBe('c')
  })
})

describe('answerForKey', () => {
  it('chooses the nth option as listed, recommended first, by its place in the request', () => {
    expect(answerForKey(choice('a', 2), 1)).toEqual({ send: { kind: 'choose', index: 2 } })
    expect(answerForKey(choice('a', 2), 2)).toEqual({ send: { kind: 'choose', index: 0 } })
  })
  it('opens "Something else" one past the last option', () => expect(answerForKey(choice('a'), 4)).toEqual({ focus: true }))
  it('does nothing beyond that', () => expect(answerForKey(choice('a'), 5)).toBeNull())
  it('approves with 1 and rejects with 2', () => {
    const a = req('a', { type: 'approval' })
    expect(answerForKey(a, 1)).toEqual({ send: { kind: 'approve' } })
    expect(answerForKey(a, 2)).toEqual({ send: { kind: 'reject' } })
    expect(answerForKey(a, 3)).toBeNull()
  })
  it('moves to the field for a question', () => {
    expect(answerForKey(req('a'), 1)).toEqual({ focus: true })
    expect(answerForKey(req('a'), 2)).toBeNull()
  })
  it('never answers a request that is answered', () => expect(answerForKey(done(choice('a', 0)), 1)).toBeNull())
})
