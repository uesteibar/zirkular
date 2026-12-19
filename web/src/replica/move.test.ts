import { describe, expect, it } from 'vitest'
import { planMove, staysInProject } from './move'
import { EMPTY_REPLICA, type Issue, type Replica } from './types'

const issue = (key: string, status: Issue['status'], rank: string, extra: Partial<Issue> = {}): Issue => ({
  key,
  project_id: 'p',
  number: 1,
  epic_id: null,
  title: key,
  description: '',
  status,
  assignee_id: null,
  due_date: null,
  complexity: null,
  labels: [],
  pull_requests: [],
  rank,
  creator_id: 'u',
  created_at: 0,
  updated_at: 0,
  paused_by: null,
  paused_at: null,
  claim: null,
  ...extra,
})

const replica = (...issues: Issue[]): Replica => ({
  ...EMPTY_REPLICA,
  issues: Object.fromEntries(issues.map((i) => [i.key, i])),
})

const r = replica(
  issue('A', 'todo', 'D'),
  issue('B', 'todo', 'M'),
  issue('C', 'todo', 'V'),
  issue('D', 'backlog', 'M'),
  issue('E', 'backlog', 'V', { epic_id: 'e1', assignee_id: 'u1' }),
)

describe('planMove', () => {
  it('moves into another status in one call, placed before the neighbor under the pointer', () => {
    const plan = planMove(r, 'D', { status: 'todo', before: 'B', after: 'A' })!
    expect(plan.move).toEqual({ status: 'todo', before: 'B', after: 'A' })
    expect(plan.patch).toBeNull()
    expect(plan.rank! > 'D' && plan.rank! < 'M').toBe(true)
  })

  it('drops into an empty column or onto a collapsed Done with only the status', () => {
    expect(planMove(r, 'D', { status: 'done' })!.move).toEqual({ status: 'done' })
  })

  it('reorders inside a column without sending a status', () => {
    const plan = planMove(r, 'C', { status: 'todo', before: 'A' })!
    expect(plan.move).toEqual({ before: 'A' })
    expect(plan.rank! < 'D').toBe(true)
  })

  it('is a no-op when the issue is dropped where it already is', () => {
    expect(planMove(r, 'B', { status: 'todo', before: 'C', after: 'A' })).toBeNull()
    expect(planMove(r, 'B', { status: 'todo', before: 'C' })).toBeNull()
  })

  it('adds a PATCH when the lane changes the epic or the assignee, once', () => {
    const plan = planMove(r, 'D', { status: 'todo', before: 'A', lane: { epic_id: 'e1' } })!
    expect(plan.move).toEqual({ status: 'todo', before: 'A' })
    expect(plan.patch).toEqual({ epic_id: 'e1' })
  })

  it('only patches when the drop stays in place in another lane', () => {
    const plan = planMove(r, 'E', { status: 'backlog', lane: { assignee_id: null } })!
    expect(plan.move).toBeNull()
    expect(plan.patch).toEqual({ assignee_id: null })
    expect(plan.rank).toBeNull()
  })

  it('does not patch a lane the issue is already in', () => {
    expect(planMove(r, 'E', { status: 'backlog', lane: { epic_id: 'e1' } })).toBeNull()
  })

  it('refuses a drop on the lane of another project', () => {
    const two = replica(issue('A', 'todo', 'D'), issue('Q', 'todo', 'M', { project_id: 'q' }))
    expect(planMove(two, 'A', { status: 'in_progress', project: 'q' })).toBeNull()
    expect(planMove(two, 'A', { status: 'in_progress', project: 'p' })!.move).toEqual({ status: 'in_progress' })
    expect(staysInProject(two.issues.A!, 'q')).toBe(false)
    expect(staysInProject(two.issues.A!, undefined)).toBe(true)
  })

  it('ignores a neighbor that is not in the target column', () => {
    expect(planMove(r, 'D', { status: 'todo', before: 'E' })!.move).toEqual({ status: 'todo' })
  })
})
