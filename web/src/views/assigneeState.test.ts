import { describe, expect, it } from 'vitest'
import type { AgentActivity } from '../replica/agentActivity'
import type { Claim, Issue, Member } from '../replica/types'
import { assigneeState } from './assigneeState'

const MINUTE = 60_000
const NOW = 10 * MINUTE
const members = {
  tenex: { id: 'tenex', short: 'Tenex', kind: 'agent' },
  ane: { id: 'ane', short: 'Ane', kind: 'human' },
} as unknown as Record<string, Member>

const claim: Claim = { member: 'tenex', session: 's1', label: 'zk-auto', url: null, renewed_at: 0, expires_at: 20 * MINUTE }
const working: AgentActivity = { project_id: 'p1', issue_key: 'APP-1', member: 'tenex', state: 'working', since: 6 * MINUTE, expires_at: 20 * MINUTE }
const queued: AgentActivity = { ...working, state: 'queued', since: 9 * MINUTE, reason: 'Agent limit: 3 sessions at once' }

const issue = (more: Partial<Issue> = {}) =>
  ({ key: 'APP-1', project_id: 'p1', status: 'in_progress', assignee_id: 'tenex', claim: null, ...more }) as Issue

const of = (i: Issue, activity?: AgentActivity) => assigneeState(i, activity, members, NOW)

describe('the assignee avatar', () => {
  it.each([
    ['no claim, idle', null, undefined, false, null, null],
    ['no claim, queued', null, queued, false, 'queued', 'Tenex · queued 1m · Agent limit: 3 sessions at once · not claimed'],
    ['no claim, working', null, working, false, 'working', 'Tenex · working for 4m · not claimed'],
    ['claimed, idle', claim, undefined, true, null, 'Tenex · claimed · zk-auto'],
    ['claimed, queued', claim, queued, true, 'queued', 'Tenex · queued 1m · Agent limit: 3 sessions at once · claimed · zk-auto'],
    ['claimed, working', claim, working, true, 'working', 'Tenex · working for 4m · claimed · zk-auto'],
  ])('%s', (_, held, activity, claimed, badge, words) => {
    expect(of(issue({ claim: held }), activity)).toEqual({ claimed, activity: badge, words })
  })

  it('shows nothing of a claim that has run out', () => {
    const stale = issue({ claim: { ...claim, expires_at: NOW } })
    expect(of(stale)).toEqual({ claimed: false, activity: null, words: null })
    expect(of(stale, working).words).toBe('Tenex · working for 4m · not claimed')
  })

  it('shows nothing of an activity that has run out', () => {
    const expired = { ...working, expires_at: NOW }
    expect(of(issue(), expired)).toEqual({ claimed: false, activity: null, words: null })
    expect(of(issue({ claim }), expired)).toEqual({ claimed: true, activity: null, words: 'Tenex · claimed · zk-auto' })
  })

  it('says now for what began under a minute ago', () => {
    expect(of(issue(), { ...working, since: NOW }).words).toBe('Tenex · working now · not claimed')
    expect(of(issue(), { ...queued, since: NOW, reason: undefined }).words).toBe('Tenex · queued now · not claimed')
  })

  it('names the holder when it is not the assignee', () => {
    const held = { ...claim, member: 'ane', label: null }
    expect(of(issue({ claim: held })).words).toBe('Tenex · claimed by Ane')
    expect(of(issue({ claim: held, assignee_id: null })).words).toBe('Claimed by Ane')
    expect(of(issue({ claim: { ...held, member: 'gone' } })).words).toBe('Tenex · claimed by someone')
  })

  it('gives a person the ring for a claim, and no badge', () => {
    const held = issue({ assignee_id: 'ane', claim: { ...claim, member: 'ane', label: null } })
    expect(of(held, working)).toEqual({ claimed: true, activity: null, words: 'Ane · claimed' })
  })
})
