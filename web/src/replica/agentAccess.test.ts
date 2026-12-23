import { describe, expect, it } from 'vitest'
import {
  ALL_AGENTS_ROW,
  agentPickMessage,
  allowedAgents,
  assignablePeople,
  pickerSelection,
  planAgentPick,
} from './agentAccess'
import { EMPTY_REPLICA, type AgentRequest, type Issue, type Member, type Project, type Replica } from './types'

const member = (id: string, kind: 'human' | 'agent', created_at: number, revoked = false): Member => ({
  id,
  kind,
  name: id[0]!.toUpperCase() + id.slice(1),
  short: id[0]!.toUpperCase() + id.slice(1),
  avatar: 'a',
  email: null,
  role: null,
  created_at,
  revoked_at: revoked ? 1 : null,
})
const project = (id: string, extra: Partial<Project> = {}): Project => ({ id, key: id.toUpperCase(), name: id, next_number: 1, created_at: 0, ...extra })
const issue = (key: string, projectId: string, extra: Partial<Issue> = {}): Issue => ({
  key,
  project_id: projectId,
  number: 1,
  epic_id: null,
  title: key,
  description: '',
  status: 'todo',
  assignee_id: null,
  labels: [],
  pull_requests: [],
  rank: 'V',
  creator_id: 'ana',
  created_at: 0,
  updated_at: 0,
  paused_by: null,
  paused_at: null,
  claim: null,
  due_date: null,
  complexity: null,
  ...extra,
})

const replica = (): Replica => ({
  ...EMPTY_REPLICA,
  members: Object.fromEntries(
    [
      member('ana', 'human', 1),
      member('dan', 'human', 2),
      member('tenex', 'agent', 3),
      member('moss', 'agent', 4),
      member('scout', 'agent', 5),
      member('gone', 'agent', 6, true),
    ].map((m) => [m.id, m]),
  ),
  projects: {
    ops: project('ops', { agent_access: 'all' }),
    lab: project('lab', { agent_access: 'selected', agents: ['moss', 'gone'] }),
    mine: project('mine', { owner_id: 'ana', agent_access: 'selected', agents: ['tenex'] }),
    open: project('open', { owner_id: 'ana', agent_access: 'all' }),
  },
})
const ids = (members: Member[] | null) => members?.map((m) => m.id) ?? null

describe('which agents can use a project', () => {
  it('opens a shared project to every active agent and a personal one to the agents it lists', () => {
    const r = replica()
    expect(ids(allowedAgents(r, r.projects.ops!))).toEqual(['tenex', 'moss', 'scout'])
    expect(ids(allowedAgents(r, r.projects.lab!))).toEqual(['moss'])
    expect(ids(allowedAgents(r, r.projects.mine!))).toEqual(['tenex'])
  })

  it('reads a project cached without a mode as shared open and personal closed', () => {
    const r = replica()
    expect(ids(allowedAgents(r, project('old')))).toEqual(['tenex', 'moss', 'scout'])
    expect(ids(allowedAgents(r, project('own', { owner_id: 'ana' })))).toEqual([])
  })

  it('offers an issue to every human and only the agents that can use its project', () => {
    const r = replica()
    expect(assignablePeople(r, 'ops')).toBeNull()
    expect(ids(assignablePeople(r, 'lab'))).toEqual(['ana', 'dan', 'moss'])
    expect(ids(assignablePeople(r, 'mine'))).toEqual(['ana', 'tenex'])
    expect(ids(assignablePeople(r, 'open'))).toEqual(['ana', 'tenex', 'moss', 'scout'])
  })
})

describe('the Allowed agents picker', () => {
  it('ticks All agents and every agent while a project is open to all', () => {
    const r = replica()
    expect(pickerSelection(r, r.projects.ops!)).toEqual([ALL_AGENTS_ROW, 'tenex', 'moss', 'scout'])
    expect(pickerSelection(r, r.projects.lab!)).toEqual(['moss', 'gone'])
  })

  it('unticking an agent of an open project keeps every other agent in one request, and Undo opens it again', () => {
    const r = replica()
    const plan = planAgentPick(r, r.projects.ops!, 'moss')
    expect(plan).toMatchObject({ body: { remove: ['moss'] }, undo: { agent_access: 'all' }, access: 'selected', agents: ['tenex', 'scout'] })
    expect(ids(plan.lost)).toEqual(['moss'])
  })

  it('ticking All agents opens a restricted project, and Undo brings back its list of active agents', () => {
    const r = replica()
    const plan = planAgentPick(r, r.projects.lab!, ALL_AGENTS_ROW)
    expect(plan).toMatchObject({ body: { agent_access: 'all' }, undo: { agent_access: 'selected', agents: ['moss'] }, access: 'all', agents: [] })
    expect(ids(plan.gained)).toEqual(['tenex', 'scout'])
    expect(plan.lost).toEqual([])
  })

  it('unticking All agents keeps every agent there now and lets no new one in', () => {
    const r = replica()
    const plan = planAgentPick(r, r.projects.ops!, ALL_AGENTS_ROW)
    expect(plan).toMatchObject({ body: { agent_access: 'selected', agents: ['tenex', 'moss', 'scout'] }, undo: { agent_access: 'all' }, lost: [], gained: [] })
  })

  it('in a restricted project a tick lets one agent in, an untick takes it out, and Undo does the other', () => {
    const r = replica()
    expect(planAgentPick(r, r.projects.lab!, 'scout')).toMatchObject({ body: { invite: ['scout'] }, undo: { remove: ['scout'] }, agents: ['moss', 'scout'] })
    expect(planAgentPick(r, r.projects.lab!, 'moss')).toMatchObject({ body: { remove: ['moss'] }, undo: { invite: ['moss'] }, agents: [] })
    expect(planAgentPick(r, r.projects.mine!, ALL_AGENTS_ROW)).toMatchObject({ body: { agent_access: 'all' }, undo: { agent_access: 'selected', agents: ['tenex'] } })
  })

  it('says what an agent taken out lost, and does not promise it back', () => {
    const r = replica()
    r.issues = {
      'OPS-1': issue('OPS-1', 'ops', { assignee_id: 'moss' }),
      'OPS-2': issue('OPS-2', 'ops', { assignee_id: 'moss' }),
      'OPS-3': issue('OPS-3', 'ops', { assignee_id: 'ana', claim: { member: 'moss', session: 's', label: null, url: null, expires_at: 9, renewed_at: 1 } }),
      'LAB-1': issue('LAB-1', 'lab', { assignee_id: 'moss' }),
    }
    const ops = r.projects.ops!
    expect(agentPickMessage(r, ops, planAgentPick(r, ops, 'moss'))).toBe('Moss can no longer use ops. OPS-1 and OPS-2 unassigned, OPS-3 released')
    expect(agentPickMessage(r, ops, planAgentPick(r, ops, 'scout'))).toBe('Scout can no longer use ops')
    const lab = r.projects.lab!
    expect(agentPickMessage(r, lab, planAgentPick(r, lab, 'scout'))).toBe('Scout can use lab')
    expect(agentPickMessage(r, lab, planAgentPick(r, lab, ALL_AGENTS_ROW))).toBe('Every agent can use lab')
    expect(agentPickMessage(r, ops, planAgentPick(r, ops, ALL_AGENTS_ROW))).toBe('New agents will not see ops')
  })

  it('says how many of its pending questions there are withdrawn', () => {
    const r = replica()
    r.issues = { 'OPS-1': issue('OPS-1', 'ops', { assignee_id: 'moss' }), 'LAB-1': issue('LAB-1', 'lab') }
    const asked = (id: string, issue_key: string, from: string, state = 'pending') => ({ id, issue_key, from, state }) as AgentRequest
    const ops = r.projects.ops!
    const toast = () => agentPickMessage(r, ops, planAgentPick(r, ops, 'moss'))
    r.requests = Object.fromEntries(
      [asked('r1', 'OPS-1', 'moss'), asked('r2', 'OPS-1', 'moss', 'answered'), asked('r3', 'OPS-1', 'scout'), asked('r4', 'LAB-1', 'moss')].map((q) => [q.id, q]),
    )
    expect(toast()).toBe('Moss can no longer use ops. OPS-1 unassigned, 1 question withdrawn')
    r.requests.r5 = asked('r5', 'OPS-1', 'moss')
    expect(toast()).toBe('Moss can no longer use ops. OPS-1 unassigned, 2 questions withdrawn')
  })

  it('counts the issues once there are too many to name', () => {
    const r = replica()
    r.issues = Object.fromEntries(['OPS-1', 'OPS-2', 'OPS-3'].map((k) => [k, issue(k, 'ops', { assignee_id: 'moss' })]))
    const ops = r.projects.ops!
    expect(agentPickMessage(r, ops, planAgentPick(r, ops, 'moss'))).toBe('Moss can no longer use ops. 3 issues unassigned')
  })
})
