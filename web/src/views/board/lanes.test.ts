import { describe, expect, it } from 'vitest'
import { EMPTY_REPLICA, type Issue, type Member, type Replica } from '../../replica/types'
import { effectiveGrouping, laneDefs, NO_LANE } from './lanes'

const member = (id: string, kind: Member['kind'], created_at: number): Member =>
  ({ id, name: id.toUpperCase(), short: id, kind, created_at, revoked_at: null }) as unknown as Member
const issue = (key: string, extra: Partial<Issue>): Issue =>
  ({ key, project_id: 'p', status: 'todo', epic_id: null, assignee_id: null, labels: [], ...extra }) as Issue

const r: Replica = {
  ...EMPTY_REPLICA,
  members: {
    ag: member('ag', 'agent', 1),
    ane: member('ane', 'human', 3),
    unai: member('unai', 'human', 2),
    idle: member('idle', 'agent', 4),
  },
  epics: {
    e1: { id: 'e1', project_id: 'p', name: 'Sync', description: '', created_at: 1 },
    e2: { id: 'e2', project_id: 'p', name: 'Empty', description: '', created_at: 2 },
    other: { id: 'other', project_id: 'q', name: 'Elsewhere', description: '', created_at: 3 },
  },
}
const issues = [
  issue('A', { epic_id: 'e1', assignee_id: 'ane' }),
  issue('B', { assignee_id: 'ag' }),
  issue('C', { epic_id: 'e2', assignee_id: 'unai', status: 'canceled' }),
]

describe('laneDefs', () => {
  it('is one lane when the board is not split', () => {
    expect(laneDefs(r, 'p', issues, 'none').map((l) => l.id)).toEqual(['_all'])
  })

  it('splits by epic, leaves out lanes without live issues, and ends with no epic', () => {
    const lanes = laneDefs(r, 'p', issues, 'epic')
    expect(lanes.map((l) => l.id)).toEqual(['e1', NO_LANE])
    expect(lanes[0]!.set).toEqual({ epic_id: 'e1' })
    expect(lanes[1]!.set).toEqual({ epic_id: null })
  })

  it('splits by assignee: humans first, then agents, then no assignee', () => {
    const lanes = laneDefs(r, 'p', [...issues, issue('D', {})], 'assignee')
    expect(lanes.map((l) => l.id)).toEqual(['ane', 'ag', NO_LANE])
    expect(lanes[0]!.set).toEqual({ assignee_id: 'ane' })
  })

  it('matches the issues of its lane', () => {
    const [lane] = laneDefs(r, 'p', issues, 'epic')
    expect(issues.filter(lane!.match).map((i) => i.key)).toEqual(['A'])
  })
})

describe('effectiveGrouping', () => {
  it('turns epic lanes off on an epic page', () => {
    expect(effectiveGrouping('epic', true)).toBe('none')
    expect(effectiveGrouping('assignee', true)).toBe('assignee')
    expect(effectiveGrouping('epic', false)).toBe('epic')
  })
})
