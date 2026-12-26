import { describe, expect, it } from 'vitest'
import { EMPTY_REPLICA, type Issue, type Member, type Project, type Replica } from '../replica/types'
import { FINISHED, getStartedSteps, HIDDEN, joinedOffer, myAgents, firstIssuePicks, nextStep, showsGetStarted, STEP } from './getStarted'

const ME = 'me'
const member = (id: string, kind: 'human' | 'agent', over: Partial<Member> = {}): Member => ({
  id, kind, name: id, short: id, avatar: 'orbit', email: null, role: null, created_at: 1, revoked_at: null, ...over,
})
const agent = (id: string, connected_by?: string, over: Partial<Member> = {}) => member(id, 'agent', { connected_by, ...over })
const shared = (id: string, over: Partial<Project> = {}): Project => ({ id, key: id.toUpperCase(), name: id, created_at: 1, ...over }) as Project
const personal = (id: string, over: Partial<Project> = {}) => shared(id, { owner_id: ME, ...over })
const issue = (key: string, project_id: string, assignee_id: string | null, status = 'todo') => ({ key, project_id, assignee_id, status }) as Issue

const byId = <T,>(list: T[], id: (x: T) => string) => Object.fromEntries(list.map((x) => [id(x), x]))
const replica = (members: Member[], projects: Project[] = [], issues: Issue[] = []): Replica => ({
  ...EMPTY_REPLICA,
  members: byId([member(ME, 'human'), ...members], (m) => m.id),
  projects: byId(projects, (p) => p.id),
  issues: byId(issues, (i) => i.key),
})

const person = { me: ME, owner: false }
const owner = { me: ME, owner: true }
const done = (r: Replica, who = person) => getStartedSteps(r, who).filter((s) => s.done).map((s) => s.id)

describe('my agents', () => {
  const r = replica([agent('mine', ME), agent('theirs', 'bea'), agent('old'), agent('gone', ME, { revoked_at: 2 })])

  it('are the active ones I connected', () => {
    expect(myAgents(r, person).map((a) => a.id)).toEqual(['mine'])
  })

  it('include those nobody is known to have connected when I own the workspace', () => {
    expect(myAgents(r, owner).map((a) => a.id)).toEqual(['mine', 'old'])
  })
})

describe('the steps', () => {
  it('are all open for a new person, in order', () => {
    const steps = getStartedSteps(replica([], [personal('p')]), person)
    expect(steps).toEqual([
      { id: STEP.connect, done: false },
      { id: STEP.project, done: false },
      { id: STEP.issue, done: false },
    ])
    expect(nextStep(steps)).toBe(STEP.connect)
  })

  it('start at step one for someone invited where others have agents and projects', () => {
    const r = replica([agent('theirs', 'bea')], [shared('web')], [issue('WEB-1', 'web', 'theirs')])
    expect(nextStep(getStartedSteps(r, person))).toBe(STEP.connect)
    // The open shared project already serves whatever agent they connect.
    expect(done(r)).toEqual([STEP.project])
  })

  it('tick the second without an agent only for a shared project open to all', () => {
    expect(done(replica([], [shared('web', { agent_access: 'selected', agents: [] })]))).toEqual([])
    expect(done(replica([], [personal('p', { agent_access: 'all' })]))).toEqual([])
  })

  it('tick the second when a shared project can be used by one of my agents', () => {
    const mine = agent('mine', ME)
    expect(done(replica([mine], [shared('web', { agent_access: 'selected', agents: [] })]))).toEqual([STEP.connect])
    expect(done(replica([mine], [shared('web', { agent_access: 'selected', agents: ['mine'] })]))).toEqual([STEP.connect, STEP.project])
    expect(done(replica([mine], [personal('p', { agent_access: 'selected', agents: ['mine'] })]))).toEqual([STEP.connect])
  })

  it('tick the third for an issue in any status assigned to one of my agents', () => {
    const members = [agent('mine', ME), agent('theirs', 'bea')]
    const projects = [personal('p', { agents: ['mine'] })]
    expect(done(replica(members, projects, [issue('P-1', 'p', 'theirs'), issue('P-2', 'p', ME), issue('P-3', 'p', null)]))).toEqual([STEP.connect])
    expect(done(replica(members, projects, [issue('P-1', 'p', 'mine', 'canceled')]))).toEqual([STEP.connect, STEP.issue])
  })
})

describe('whether it shows', () => {
  const open = getStartedSteps(replica([]), person)
  const all = getStartedSteps(replica([agent('mine', ME)], [shared('web')], [issue('WEB-1', 'web', 'mine', 'done')]), person)

  it('shows while a step is open and the replica is caught up', () => {
    expect(showsGetStarted(open, '', true)).toBe(true)
    expect(showsGetStarted(open, '', false)).toBe(false)
    expect(showsGetStarted(all, '', true)).toBe(false)
  })

  it('stays away once hidden or finished, whatever opens again', () => {
    expect(showsGetStarted(open, HIDDEN, true)).toBe(false)
    expect(showsGetStarted(open, FINISHED, true)).toBe(false)
  })
})

describe('the first issue', () => {
  it('goes to a shared project one of my agents can use, before a personal one', () => {
    const a = agent('a', ME)
    const b = agent('b', ME)
    const r = replica([a, b], [personal('p', { agents: ['a'] }), shared('web', { agent_access: 'selected', agents: ['b'] })])
    expect(firstIssuePicks(r, [a, b])).toEqual({ assignee: 'b', project: 'web' })
  })

  it('goes to the personal project that lists the agent when no shared one does', () => {
    const a = agent('a', ME)
    expect(firstIssuePicks(replica([a], [personal('p', { agents: ['a'] })]), [a])).toEqual({ assignee: 'a', project: 'p' })
  })

  it('has nothing to pick when no project takes an agent of mine', () => {
    const a = agent('a', ME)
    expect(firstIssuePicks(replica([a], [personal('p')]), [a])).toBeNull()
    expect(firstIssuePicks(replica([], [shared('web')]), [])).toBeNull()
  })
})

describe('what the sheet offers once an agent joined', () => {
  const joined = agent('new', ME)

  it('is a shared project while it can use none', () => {
    expect(joinedOffer(replica([joined], [personal('p')]), person, joined)).toBe(STEP.project)
    const closed = replica([joined, agent('a', ME)], [shared('web', { agent_access: 'selected', agents: ['a'] })])
    expect(joinedOffer(closed, person, joined)).toBe(STEP.project)
  })

  it('is its first issue once a shared project takes it', () => {
    expect(joinedOffer(replica([joined], [shared('web')]), person, joined)).toBe(STEP.issue)
  })

  it('is nothing when no step is open', () => {
    const r = replica([joined, agent('a', ME)], [shared('web')], [issue('WEB-1', 'web', 'a')])
    expect(joinedOffer(r, person, joined)).toBeNull()
  })
})
