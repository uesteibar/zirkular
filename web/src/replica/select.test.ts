import { describe, expect, it } from 'vitest'
import { archivedEpics, epicProgress, projectEpics, projectRecurrences, pauseOffered, visibleRecurrences, waitingOn } from './select'
import { EMPTY_REPLICA, type AgentRequest, type Issue, type Member, type Project, type Recurrence, type Replica } from './types'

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
const issue = (assignee: string | null, pausedBy: string | null = null): Issue => ({
  key: 'ZIR-1',
  project_id: 'p',
  number: 1,
  epic_id: null,
  title: 't',
  description: '',
  status: 'todo',
  assignee_id: assignee,
  due_date: null,
  complexity: null,
  labels: [],
  pull_requests: [],
  rank: 'V',
  creator_id: 'h',
  created_at: 0,
  updated_at: 0,
  paused_by: pausedBy,
  paused_at: pausedBy ? 1 : null,
  claim: null,
})
const replica = (i: Issue): Replica => ({
  ...EMPTY_REPLICA,
  issues: { [i.key]: i },
  members: { h: member('h', 'human'), a: member('a', 'agent') },
})

describe('pauseOffered', () => {
  it('is offered for an issue an agent has, and not for one a person has or nobody has', () => {
    expect(pauseOffered(replica(issue('a')), 'ZIR-1')).toBe(true)
    expect(pauseOffered(replica(issue('h')), 'ZIR-1')).toBe(false)
    expect(pauseOffered(replica(issue(null)), 'ZIR-1')).toBe(false)
  })

  it('stays offered while the issue is paused, so a pause can always be lifted', () => {
    expect(pauseOffered(replica(issue('h', 'h')), 'ZIR-1')).toBe(true)
  })

  it('is not offered for an issue that does not exist', () => {
    expect(pauseOffered(replica(issue('a')), 'ZIR-9')).toBe(false)
  })
})

const request = (id: string, issueKey: string, to: string, state: AgentRequest['state'] = 'pending', at = 1): AgentRequest => ({
  id,
  issue_key: issueKey,
  from: 'a',
  to,
  title: 't',
  blocks: [{ type: 'free_text', id: 'free_text' }],
  state,
  answer: null,
  created_at: at,
})

describe('waitingOn', () => {
  const withRequests = (...rs: AgentRequest[]): Replica => ({
    ...replica(issue('a')),
    requests: Object.fromEntries(rs.map((r) => [r.id, r])),
  })

  it('is nothing while no request is pending on the issue', () => {
    expect(waitingOn(withRequests(request('r1', 'ZIR-1', 'h', 'answered'), request('r2', 'ZIR-2', 'h')), 'ZIR-1', 'h')).toBeNull()
  })

  it('is mine when a pending request is for me, even if another is for someone else', () => {
    const r = withRequests(request('r1', 'ZIR-1', 'x', 'pending', 1), request('r2', 'ZIR-1', 'h', 'pending', 2))
    expect(waitingOn(r, 'ZIR-1', 'h')).toEqual({ mine: true, who: 'h' })
  })

  it('names the person who has to answer when it is not me, the oldest request first', () => {
    const r = withRequests(request('r1', 'ZIR-1', 'x', 'pending', 5), request('r2', 'ZIR-1', 'y', 'pending', 2))
    expect(waitingOn(r, 'ZIR-1', 'h')).toEqual({ mine: false, who: 'y' })
  })
})

describe('archived epics', () => {
  const epic = (id: string, archived: boolean, project = 'p') => ({ id, project_id: project, name: id, description: '', created_at: id.charCodeAt(0), archived })
  const r: Replica = { ...EMPTY_REPLICA, epics: { a: epic('a', false), b: epic('b', true), c: epic('c', true, 'q'), d: epic('d', false) } }

  it('the pickable epics leave out the archived ones, which are listed on their own', () => {
    expect(projectEpics(r, 'p').map((e) => e.id)).toEqual(['a', 'd'])
    expect(archivedEpics(r, 'p').map((e) => e.id)).toEqual(['b'])
  })

  it('an epic cached before archiving counts as live', () => {
    const old: Replica = { ...EMPTY_REPLICA, epics: { a: { id: 'a', project_id: 'p', name: 'a', description: '', created_at: 1 } } }
    expect(projectEpics(old, 'p')).toHaveLength(1)
  })
})

describe('epicProgress', () => {
  const at = (status: Issue['status']): Issue => ({ ...issue(null), status })

  it('counts finished issues, done and canceled, out of all of them', () => {
    expect(epicProgress([at('done'), at('canceled'), at('todo'), at('in_progress')])).toEqual({ done: 2, total: 4, share: 0.5 })
  })

  it('an empty epic has no progress to show', () => {
    expect(epicProgress([])).toEqual({ done: 0, total: 0, share: 0 })
  })
})

describe('recurrences', () => {
  const rec = (id: string, project: string, created_at: number) =>
    ({ id, project_id: project, created_at }) as Recurrence
  const r: Replica = {
    ...EMPTY_REPLICA,
    projects: { p: { id: 'p' } as Project },
    recurrences: { a: rec('a', 'p', 1), b: rec('b', 'p', 3), c: rec('c', 'gone', 2) },
  }

  it("a project's are newest first", () => {
    expect(projectRecurrences(r, 'p').map((x) => x.id)).toEqual(['b', 'a'])
  })

  it('those of a deleted project show nowhere until the project comes back', () => {
    expect(visibleRecurrences(r).map((x) => x.id).sort()).toEqual(['a', 'b'])
    expect(projectRecurrences(r, 'gone')).toEqual([])
  })
})
