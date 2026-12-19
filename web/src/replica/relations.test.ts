import { describe, expect, it } from 'vitest'
import { closePlan, linkProblem, mentionsOf, openBlockers, parentOf, progress, relationsOf, subIssues } from './relations'
import { EMPTY_REPLICA, type Issue, type IssueLink as Link, type Member, type Mention, type Replica, type Status } from './types'

const member = (id: string, kind: Member['kind']): Member => ({
  id,
  kind,
  name: id,
  short: id,
  avatar: 'X',
  email: null,
  role: 'Member',
  created_at: 0,
  revoked_at: null,
})
const issue = (n: number, status: Status = 'todo', assignee: string | null = null, project = 'p'): Issue => ({
  key: `ZIR-${n}`,
  project_id: project,
  number: n,
  epic_id: null,
  title: `Issue ${n}`,
  description: '',
  status,
  assignee_id: assignee,
  due_date: null,
  complexity: null,
  labels: [],
  pull_requests: [],
  rank: 'V',
  creator_id: 'h',
  created_at: 0,
  updated_at: 0,
  paused_by: null,
  paused_at: null,
  claim: null,
})
const replica = (issues: Issue[], links: Link[] = [], mentions: Mention[] = []): Replica => ({
  ...EMPTY_REPLICA,
  issues: Object.fromEntries(issues.map((i) => [i.key, i])),
  members: { h: member('h', 'human'), a: member('a', 'agent') },
  links,
  mentions,
})
/** `parent` has the sub-issue `child`: the link reads from the child. */
const sub = (parent: number, child: number): Link => ({ kind: 'parent', from: `ZIR-${child}`, to: `ZIR-${parent}` })
const blocks = (from: number, to: number): Link => ({ kind: 'blocks', from: `ZIR-${from}`, to: `ZIR-${to}` })

describe('sub-issues', () => {
  const links = [sub(1, 2), sub(1, 3), sub(9, 4)]

  it('lists the children of a parent and finds the parent of a child', () => {
    const r = replica([], links)
    expect(subIssues(r, 'ZIR-1')).toEqual(['ZIR-2', 'ZIR-3'])
    expect(parentOf(r, 'ZIR-3')).toBe('ZIR-1')
    expect(parentOf(r, 'ZIR-1')).toBeNull()
  })

  it('counts Done and Canceled sub-issues as finished, and says nothing for an issue with none', () => {
    const r = replica([issue(1), issue(2, 'done'), issue(3, 'canceled'), issue(5, 'todo')], [...links, sub(1, 5)])
    expect(progress(r, 'ZIR-1')).toEqual({ done: 2, total: 3 })
    expect(progress(r, 'ZIR-7')).toBeNull()
  })

  it('leaves out sub-issues that no longer exist', () => {
    const r = replica([issue(1), issue(2, 'done')], links)
    expect(progress(r, 'ZIR-1')).toEqual({ done: 1, total: 1 })
  })
})

describe('relationsOf', () => {
  it('reads each link from the side of the issue asking', () => {
    const r = replica([], [
      blocks(1, 2),
      blocks(3, 1),
      { kind: 'relates', from: 'ZIR-4', to: 'ZIR-1' },
      { kind: 'duplicate_of', from: 'ZIR-1', to: 'ZIR-5' },
      { kind: 'duplicate_of', from: 'ZIR-6', to: 'ZIR-1' },
    ])
    expect(relationsOf(r, 'ZIR-1')).toEqual({
      blockedBy: ['ZIR-3'],
      blocks: ['ZIR-2'],
      related: ['ZIR-4'],
      duplicateOf: ['ZIR-5'],
      duplicatedBy: ['ZIR-6'],
    })
  })
})

describe('openBlockers', () => {
  it('goes away once every blocker is Done or Canceled', () => {
    const links = [blocks(2, 1), blocks(3, 1)]
    expect(openBlockers(replica([issue(1), issue(2, 'in_progress'), issue(3, 'done')], links), 'ZIR-1')).toEqual(['ZIR-2'])
    expect(openBlockers(replica([issue(1), issue(2, 'canceled'), issue(3, 'done')], links), 'ZIR-1')).toEqual([])
  })
})

describe('linkProblem', () => {
  const issues = [issue(1), issue(2), issue(3), issue(4, 'todo', null, 'other')]
  const problem = (links: Link[], kind: Link['kind'], from: string, to: string) => linkProblem(replica(issues, links), kind, from, to)?.line ?? null

  it('refuses a link to itself and a pair that is already linked, whichever way round', () => {
    expect(problem([], 'blocks', 'ZIR-1', 'ZIR-1')).toMatch(/itself/)
    expect(problem([blocks(1, 2)], 'relates', 'ZIR-2', 'ZIR-1')).toMatch(/already/i)
    expect(problem([], 'blocks', 'ZIR-1', 'ZIR-2')).toBeNull()
  })

  it('keeps sub-issues to one level, in one project, with one parent', () => {
    expect(problem([sub(1, 2)], 'parent', 'ZIR-3', 'ZIR-2')).toMatch(/one level/)
    expect(problem([sub(1, 2)], 'parent', 'ZIR-1', 'ZIR-3')).toMatch(/one level/)
    expect(problem([sub(1, 2)], 'parent', 'ZIR-2', 'ZIR-3')).toMatch(/already/i)
    expect(problem([], 'parent', 'ZIR-4', 'ZIR-1')).toMatch(/project/)
    expect(problem([], 'parent', 'ZIR-2', 'ZIR-1')).toBeNull()
  })

  it('refuses a block that would close a loop, however long', () => {
    expect(problem([blocks(1, 2), blocks(2, 3)], 'blocks', 'ZIR-3', 'ZIR-1')).toMatch(/loop/i)
    expect(problem([blocks(1, 2), blocks(2, 3)], 'blocks', 'ZIR-1', 'ZIR-3')).toBeNull()
  })

  it('refuses another project for every kind', () => {
    expect(problem([], 'blocks', 'ZIR-1', 'ZIR-4')).toMatch(/project/)
  })
})

describe('closePlan', () => {
  it('closes the open sub-issues and leaves finished ones alone', () => {
    const r = replica([issue(1), issue(2, 'in_progress'), issue(3, 'done'), issue(4, 'backlog')], [sub(1, 2), sub(1, 3), sub(1, 4)])
    const plan = closePlan(r, 'ZIR-1', 'h')
    expect(plan.close.map((i) => i.key)).toEqual(['ZIR-2', 'ZIR-4'])
    expect(plan.stay).toEqual([])
  })

  it("keeps an agent's sub-issues open, because a human cannot move them", () => {
    const r = replica([issue(1), issue(2, 'todo', 'a'), issue(3, 'todo', 'h')], [sub(1, 2), sub(1, 3)])
    const plan = closePlan(r, 'ZIR-1', 'h')
    expect(plan.close.map((i) => i.key)).toEqual(['ZIR-3'])
    expect(plan.stay.map((i) => i.key)).toEqual(['ZIR-2'])
  })

  it('lets an agent close its own sub-issues', () => {
    const r = replica([issue(1), issue(2, 'todo', 'a')], [sub(1, 2)])
    expect(closePlan(r, 'ZIR-1', 'a').close.map((i) => i.key)).toEqual(['ZIR-2'])
  })
})

describe('mentionsOf', () => {
  it('lists where an issue is named, oldest first, and leaves out issues that are gone', () => {
    const mention = (from: string, to: string, at: number): Mention => ({ from, to, comment_id: null, actor: 'h', at })
    const r = replica([issue(1), issue(2), issue(3)], [], [mention('ZIR-3', 'ZIR-1', 9), mention('ZIR-2', 'ZIR-1', 5), mention('ZIR-2', 'ZIR-3', 1), mention('ZIR-8', 'ZIR-1', 2)])
    expect(mentionsOf(r, 'ZIR-1').map((m) => m.from)).toEqual(['ZIR-2', 'ZIR-3'])
  })

  it('shows one entry per issue, with the latest mention', () => {
    const mention = (from: string, to: string, at: number, actor = 'h', comment_id: string | null = null): Mention => ({ from, to, comment_id, actor, at })
    const r = replica(
      [issue(1), issue(2), issue(3)],
      [],
      [mention('ZIR-2', 'ZIR-1', 5, 'h'), mention('ZIR-3', 'ZIR-1', 6), mention('ZIR-2', 'ZIR-1', 9, 'a', 'c1'), mention('ZIR-2', 'ZIR-1', 7, 'h', 'c2')],
    )
    const found = mentionsOf(r, 'ZIR-1')
    expect(found.map((m) => [m.from, m.at, m.actor])).toEqual([
      ['ZIR-3', 6, 'h'],
      ['ZIR-2', 9, 'a'],
    ])
  })
})
