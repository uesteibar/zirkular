import { describe, expect, it } from 'vitest'
import { applyEvent, applyEvents, fromSnapshot, isKnownKind, mergeHistory } from './reducer'
import { EMPTY_REPLICA, type Issue, type LogEvent, type Replica, type Snapshot } from './types'

let seq = 0
const ev = (kind: string, payload: object, extra: Partial<LogEvent> = {}): LogEvent => ({
  seq: ++seq,
  at: 1_000 + seq,
  actor: 'u1',
  kind,
  issue_key: null,
  payload,
  ...extra,
})

const issueCreated = (key = 'ZIR-1', payload: object = {}) =>
  ev(
    'issue.created',
    {
      project_id: 'p1',
      number: 1,
      epic_id: null,
      title: 'First',
      description: '',
      status: 'todo',
      assignee_id: null,
      labels: [],
      rank: 'V',
      ...payload,
    },
    { issue_key: key },
  )

const withIssue = (): Replica => applyEvents(EMPTY_REPLICA, [issueCreated()])

const issue = (r: Replica, key = 'ZIR-1'): Issue => r.issues[key]!

describe('epics', () => {
  const base = () =>
    applyEvents(EMPTY_REPLICA, [
      ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      ev('epic.created', { id: 'e1', project_id: 'p1', name: 'Sync', description: 'Offline first' }),
      issueCreated('ZIR-1'),
    ])

  it('keeps the description an epic is created with, and changes it', () => {
    let r = base()
    expect(r.epics.e1!.description).toBe('Offline first')
    r = applyEvent(r, ev('epic.updated', { id: 'e1', description: { from: 'Offline first', to: 'Sync everywhere' } }))
    expect(r.epics.e1).toMatchObject({ name: 'Sync', description: 'Sync everywhere' })
  })

  it('archives and unarchives an epic from epic.updated, and an epic starts unarchived', () => {
    let r = base()
    expect(r.epics.e1!.archived).toBe(false)
    r = applyEvent(r, ev('epic.updated', { id: 'e1', archived: true }))
    expect(r.epics.e1).toMatchObject({ name: 'Sync', archived: true })
    r = applyEvent(r, ev('epic.updated', { id: 'e1', name: { from: 'Sync', to: 'Sync 2' } }))
    expect(r.epics.e1!.archived).toBe(true)
    r = applyEvent(r, ev('epic.updated', { id: 'e1', archived: false }))
    expect(r.epics.e1!.archived).toBe(false)
  })

  it('archiving leaves the issues in the epic', () => {
    let r = applyEvent(base(), ev('issue.updated', { epic: { from: null, to: 'e1' } }, { issue_key: 'ZIR-1' }))
    r = applyEvent(r, ev('epic.updated', { id: 'e1', archived: true }))
    expect(r.issues['ZIR-1']!.epic_id).toBe('e1')
  })

  it('a restored epic comes back archived as it was', () => {
    let r = applyEvent(base(), ev('epic.updated', { id: 'e1', archived: true }))
    r = applyEvent(r, ev('epic.deleted', { id: 'e1', project_id: 'p1', name: 'Sync', issues: 0 }))
    r = applyEvent(r, ev('epic.restored', { id: 'e1', project_id: 'p1', name: 'Sync', description: '', created_at: 1, archived: true }))
    expect(r.epics.e1!.archived).toBe(true)
  })

  it('an epic created without a description has an empty one', () => {
    const r = applyEvent(base(), ev('epic.created', { id: 'e2', project_id: 'p1', name: 'Plain' }))
    expect(r.epics.e2!.description).toBe('')
  })

  it('a deleted epic goes away and its issues stay, without an epic', () => {
    let r = applyEvent(base(), ev('issue.updated', { epic: { from: null, to: 'e1' } }, { issue_key: 'ZIR-1' }))
    r = applyEvents(r, [
      ev('issue.updated', { epic: { from: 'e1', to: null } }, { issue_key: 'ZIR-1' }),
      ev('epic.deleted', { id: 'e1', project_id: 'p1', name: 'Sync', issues: 1 }),
    ])
    expect(r.epics).toEqual({})
    expect(issue(r).epic_id).toBeNull()
  })
})

describe('personal projects', () => {
  const personal = () =>
    applyEvents(EMPTY_REPLICA, [
      ev('project.created', { id: 'pp', key: 'ANA', name: 'Ana', owner_id: 'u1' }),
      ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
    ])

  it('knows who owns a project, and that a shared one has no owner', () => {
    const r = personal()
    expect(r.projects.pp!.owner_id).toBe('u1')
    expect(r.projects.p1!.owner_id ?? null).toBeNull()
  })

  it('lets agents in and takes them out, each once, in the order they came', () => {
    let r = personal()
    r = applyEvent(r, ev('project.agent_invited', { id: 'pp', member: 'a1' }))
    r = applyEvent(r, ev('project.agent_invited', { id: 'pp', member: 'a2' }))
    r = applyEvent(r, ev('project.agent_invited', { id: 'pp', member: 'a1' }))
    expect(r.projects.pp!.agents).toEqual(['a1', 'a2'])
    r = applyEvent(r, ev('project.agent_removed', { id: 'pp', member: 'a1' }))
    expect(r.projects.pp!.agents).toEqual(['a2'])
  })

  it('ignores an invitation to a project the replica does not hold', () => {
    const r = applyEvent(EMPTY_REPLICA, ev('project.agent_invited', { id: 'gone', member: 'a1' }))
    expect(r.projects).toEqual({})
  })

  it('reads owner and agents from a snapshot', () => {
    const r = fromSnapshot({
      seq: 4,
      members: [],
      projects: [{ id: 'pp', key: 'ANA', name: 'Ana', next_number: 1, created_at: 1, owner_id: 'u1', agents: ['a1'] }],
      epics: [],
      labels: [],
      issues: [],
    })
    expect(r.projects.pp).toMatchObject({ owner_id: 'u1', agents: ['a1'] })
  })
})

describe('project.deleted', () => {
  it('removes the project with its epics, issues, requests and history, and leaves other projects', () => {
    const request = ev('request.created', { id: 'r1', to: 'u2', title: 'OK?', blocks: [{ type: 'approval', id: 'approval' }] }, { issue_key: 'ZIR-1' })
    let r = applyEvents(EMPTY_REPLICA, [
      ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      ev('project.created', { id: 'p2', key: 'OTH', name: 'Other' }),
      ev('epic.created', { id: 'e1', project_id: 'p1', name: 'Epic' }),
      issueCreated('ZIR-1'),
      issueCreated('OTH-1', { project_id: 'p2' }),
      request,
    ])
    r = applyEvent(r, ev('project.deleted', { id: 'p1', key: 'ZIR', name: 'Zirkular', issues: 1 }))
    expect(Object.keys(r.projects)).toEqual(['p2'])
    expect(r.epics).toEqual({})
    expect(Object.keys(r.issues)).toEqual(['OTH-1'])
    expect(r.requests).toEqual({})
    expect(Object.keys(r.history)).toEqual(['OTH-1'])
  })
})

describe('issue.deleted', () => {
  it('removes the issue, its requests and its history, and leaves the others', () => {
    const request = (id: string, key: string) =>
      ev('request.created', { id, to: 'u2', title: 'OK?', blocks: [{ type: 'approval', id: 'approval' }] }, { issue_key: key })
    const comment = ev('comment.created', { id: 'c1', body: 'hi', mentions: [] }, { issue_key: 'ZIR-1' })
    let r = applyEvents(EMPTY_REPLICA, [issueCreated('ZIR-1'), issueCreated('ZIR-2'), comment, request('r1', 'ZIR-1'), request('r2', 'ZIR-2')])
    r = applyEvent(r, ev('issue.deleted', { key: 'ZIR-1', title: 'First', project_id: 'p1' }, { issue_key: 'ZIR-1' }))
    expect(Object.keys(r.issues)).toEqual(['ZIR-2'])
    expect(Object.keys(r.requests)).toEqual(['r2'])
    expect(r.history['ZIR-1']).toBeUndefined()
    expect(r.history['ZIR-2']).toHaveLength(2)
  })

  it('does not fail on an issue the replica never held', () => {
    const r = withIssue()
    expect(applyEvent(r, ev('issue.deleted', { key: 'ZIR-9' }, { issue_key: 'ZIR-9' })).issues).toEqual(r.issues)
  })
})

describe('restores', () => {
  const kept = <T extends object>(row: T, at: number) => ({ seq: at, ...row })
  const project = { id: 'p1', key: 'ZIR', name: 'Zirkular', next_number: 3, created_at: 900 }
  const restoredIssue = (key: string, extra: object = {}) => ({
    ...issue(applyEvents(EMPTY_REPLICA, [issueCreated(key)]), key),
    updated_at: 1_010,
    ...extra,
  })
  const atThree = { due_date: '2027-01-15', due_time: '15:00', due_tz: 'America/New_York', due_at: 1_800_043_200_000 }
  const request = { id: 'r1', issue_key: 'ZIR-1', from: 'a1', to: 'u1', title: 'Why?', blocks: [{ type: 'free_text', id: 'free_text' }], state: 'pending', answer: null, withdrawal: null, created_at: 1_005 }
  const slice = (key: string) => ({
    issue: restoredIssue(key),
    comments: [kept({ id: 'c1', issue_key: key, author_id: 'u1', body: 'hi', mentions: [], at: 1_006 }, 6)],
    requests: [kept({ ...request, issue_key: key }, 7)],
    links: [kept({ kind: 'blocks', from: key, to: 'ZIR-9' }, 8)],
    mentions: [kept({ from: key, to: 'ZIR-9', comment_id: null, actor: 'u1', at: 1_004 }, 9)],
  })

  it('an issue comes back with its requests, links and mentions, as it was', () => {
    const was = { ...slice('ZIR-2'), issue: restoredIssue('ZIR-2', atThree) }
    const r = applyEvent(withIssue(), ev('issue.restored', was, { issue_key: 'ZIR-2' }))
    expect(issue(r, 'ZIR-2')).toEqual(was.issue)
    expect(r.requests['r1']).toEqual({ ...request, issue_key: 'ZIR-2' })
    expect(r.links).toEqual([{ kind: 'blocks', from: 'ZIR-2', to: 'ZIR-9' }])
    expect(r.mentions).toEqual([{ from: 'ZIR-2', to: 'ZIR-9', comment_id: null, actor: 'u1', at: 1_004 }])
  })

  it('a moved issue arrives under its new key with what it took, and takes the project’s next number', () => {
    const brought = slice('ZIR-5')
    const moved = { from: 'ZIR-7', root: 'ZIR-7', ...brought, issue: { ...brought.issue, number: 5, ...atThree } }
    const before = applyEvent(EMPTY_REPLICA, ev('project.created', project))
    const r = applyEvent(before, ev('issue.moved', moved, { issue_key: 'ZIR-5' }))
    expect(issue(r, 'ZIR-5')).toEqual({ ...moved.issue, claim: null })
    expect(r.requests['r1']).toEqual({ ...request, issue_key: 'ZIR-5' })
    expect(r.links).toEqual([{ kind: 'blocks', from: 'ZIR-5', to: 'ZIR-9' }])
    expect(r.history['ZIR-5']?.map((e) => e.kind)).toEqual(['issue.moved'])
    expect(r.projects['p1']?.next_number).toBe(6)
  })

  it('an epic comes back as it was', () => {
    const epic = { id: 'e1', project_id: 'p1', name: 'Board', description: 'Columns', created_at: 950, archived: false }
    expect(applyEvent(EMPTY_REPLICA, ev('epic.restored', epic)).epics).toEqual({ e1: epic })
  })

  it('a project comes back with its epics and issues', () => {
    const epic = { id: 'e1', project_id: 'p1', name: 'Board', description: '', created_at: 950 }
    const r = applyEvent(EMPTY_REPLICA, ev('project.restored', { id: 'p1', project, epics: [epic], issues: [slice('ZIR-1'), slice('ZIR-2')] }))
    expect(r.projects).toEqual({ p1: project })
    expect(r.epics).toEqual({ e1: epic })
    expect(Object.keys(r.issues)).toEqual(['ZIR-1', 'ZIR-2'])
    expect(r.links).toHaveLength(2)
  })

  it('a reopened request is pending again with no answer', () => {
    let r = applyEvents(withIssue(), [
      ev('request.created', { id: 'r1', to: 'u1', title: 'Why?', blocks: [{ type: 'free_text', id: 'free_text' }] }, { issue_key: 'ZIR-1', actor: 'a1' }),
      ev('request.answered', { id: 'r1', words: 'Because' }, { issue_key: 'ZIR-1' }),
    ])
    r = applyEvent(r, ev('request.reopened', { id: 'r1' }, { issue_key: 'ZIR-1' }))
    expect(r.requests['r1']).toMatchObject({ state: 'pending', answer: null })
  })
})

// A kind this bundle does not know drops the cache, so every kind the server writes is listed.
describe('isKnownKind', () => {
  it.each([
    'issue.restored',
    'issue.moved',
    'epic.restored',
    'project.restored',
    'request.reopened',
    'issue.text_settled',
    'issue.linked',
    'issue.unlinked',
    'project.agent_access',
    'file.added',
    'file.removed',
    'file.restored',
    'inbox.marked',
    'notifications.updated',
  ])('knows %s', (kind) => {
    expect(isKnownKind(kind)).toBe(true)
  })
})

describe('applyEvent', () => {
  it('adds a member with the join time as created_at', () => {
    const e = ev('member.joined', { id: 'a1', kind: 'agent', name: 'Forge', short: 'Forge', avatar: 'stack', email: null, role: null })
    const r = applyEvent(EMPTY_REPLICA, e)
    expect(r.members.a1).toMatchObject({ name: 'Forge', kind: 'agent', created_at: e.at, revoked_at: null })
  })

  it('knows who connected an agent, from its joining or from a later write', () => {
    const joined = { kind: 'agent', short: 'Forge', avatar: 'stack', email: null, role: null }
    let r = applyEvent(EMPTY_REPLICA, ev('member.joined', { ...joined, id: 'a1', name: 'Forge', connected_by: 'u1' }))
    r = applyEvent(r, ev('member.joined', { ...joined, id: 'a2', name: 'Scout' }))
    expect(r.members.a1!.connected_by).toBe('u1')
    expect(r.members.a2!.connected_by).toBeUndefined()
    r = applyEvent(r, ev('member.updated', { id: 'a2', connected_by: { from: '', to: 'u1' } }, { actor: 'system' }))
    expect(r.members.a2).toMatchObject({ connected_by: 'u1', name: 'Scout' })
  })

  it('renames a member and keeps the rest', () => {
    let r = applyEvent(EMPTY_REPLICA, ev('member.joined', { id: 'a1', kind: 'agent', name: 'Forge', short: 'Forge', avatar: 'stack', email: null, role: null }))
    r = applyEvent(r, ev('member.updated', { id: 'a1', name: { from: 'Forge', to: 'Forge 2' }, short: { from: 'Forge', to: 'F2' } }))
    expect(r.members.a1).toMatchObject({ name: 'Forge 2', short: 'F2', avatar: 'stack' })
  })

  it('keeps the image an agent joined with, replaces it, and clears it', () => {
    const png = 'data:image/png;base64,iVBORw0KGgo='
    const webp = 'data:image/webp;base64,UklGRg=='
    let r = applyEvent(EMPTY_REPLICA, ev('member.joined', { id: 'a1', kind: 'agent', name: 'Forge', short: 'Forge', avatar: 'stack', avatar_image: png, email: null, role: null }))
    expect(r.members.a1!.avatar_image).toBe(png)
    r = applyEvent(r, ev('member.updated', { id: 'a1', avatar_image: { to: webp } }))
    expect(r.members.a1).toMatchObject({ avatar_image: webp, name: 'Forge' })
    r = applyEvent(r, ev('member.updated', { id: 'a1', avatar_image: { to: '' } }))
    expect(r.members.a1!.avatar_image).toBeNull()
  })

  it('reduces a member who joined before images existed', () => {
    let r = applyEvent(EMPTY_REPLICA, ev('member.joined', { id: 'a1', kind: 'agent', name: 'Forge', short: 'Forge', avatar: 'stack', email: null, role: null }))
    expect(r.members.a1!.avatar_image).toBeUndefined()
    r = applyEvent(r, ev('member.updated', { id: 'a1', name: { from: 'Forge', to: 'F' } }))
    expect(r.members.a1!.avatar_image).toBeUndefined()
  })

  it('takes who is removed from the workspace as gone, and who comes back as here', () => {
    const base = applyEvent(EMPTY_REPLICA, ev('member.joined', { id: 'u2', kind: 'human', name: 'Leo', short: 'Leo', avatar: 'LE', email: null, role: null }))
    const out = ev('workspace.member_removed', { id: 'w1', member: 'u2' })
    const removed = applyEvent(base, out)
    expect(removed.members.u2!.revoked_at).toBe(out.at)
    expect(applyEvent(removed, ev('workspace.member_added', { id: 'w1', member: 'u2', role: 'member' })).members.u2!.revoked_at).toBeNull()
  })

  it('lets a project that moved to another workspace go, with its issues', () => {
    const base = applyEvents(EMPTY_REPLICA, [ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }), issueCreated()])
    const next = applyEvent(base, ev('project.transferred', { id: 'p1', from: 'w1', to: 'w2' }))
    expect([next.projects, next.issues]).toEqual([{}, {}])
  })

  it('marks a member revoked at the event time', () => {
    let r = applyEvent(EMPTY_REPLICA, ev('member.joined', { id: 'a1', kind: 'agent', name: 'F', short: 'F', avatar: 'star', email: null, role: null }))
    const e = ev('member.revoked', { id: 'a1' })
    r = applyEvent(r, e)
    expect(r.members.a1!.revoked_at).toBe(e.at)
  })

  it('creates projects, epics and labels, and renames them', () => {
    let r = applyEvent(EMPTY_REPLICA, ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }))
    r = applyEvent(r, ev('epic.created', { id: 'e1', project_id: 'p1', name: 'Sync' }))
    r = applyEvent(r, ev('label.created', { name: 'bug' }))
    r = applyEvent(r, ev('epic.updated', { id: 'e1', name: { from: 'Sync', to: 'Change log' } }))
    r = applyEvent(r, ev('project.updated', { id: 'p1', name: { from: 'Zirkular', to: 'Zirkular 2' } }))
    expect(r.projects.p1).toMatchObject({ key: 'ZIR', name: 'Zirkular 2', next_number: 1 })
    expect(r.epics.e1!.name).toBe('Change log')
    expect(r.labels).toEqual(['bug'])
  })

  it('takes the new key of a personal project that gave its own up, and keeps its name', () => {
    let r = applyEvent(EMPTY_REPLICA, ev('project.created', { id: 'p1', key: 'ACME', name: 'Acme', owner_id: 'a1' }))
    r = applyEvent(r, ev('project.updated', { id: 'p1', key: { from: 'ACME', to: 'ACME2' } }))
    expect(r.projects.p1).toMatchObject({ key: 'ACME2', name: 'Acme', owner_id: 'a1' })
  })

  it('sets, changes and clears a project icon without touching its name', () => {
    let r = applyEvent(EMPTY_REPLICA, ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }))
    r = applyEvent(r, ev('project.updated', { id: 'p1', icon: { from: '', to: 'rocket' } }))
    expect(r.projects.p1).toMatchObject({ name: 'Zirkular', icon: 'rocket' })
    r = applyEvent(r, ev('project.updated', { id: 'p1', icon: { from: 'rocket', to: 'house' } }))
    expect(r.projects.p1!.icon).toBe('house')
    r = applyEvent(r, ev('project.updated', { id: 'p1', name: { from: 'Zirkular', to: 'Z' } }))
    expect(r.projects.p1).toMatchObject({ name: 'Z', icon: 'house' })
    r = applyEvent(r, ev('project.updated', { id: 'p1', icon: { from: 'house', to: '' } }))
    expect(r.projects.p1!.icon).toBeUndefined()
  })

  it('creates an issue with the actor as creator and bumps the project counter', () => {
    let r = applyEvent(EMPTY_REPLICA, ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }))
    const e = issueCreated('ZIR-1', { number: 1 })
    r = applyEvent(r, e)
    expect(issue(r)).toMatchObject({ key: 'ZIR-1', creator_id: 'u1', created_at: e.at, updated_at: e.at, rank: 'V', paused_by: null })
    expect(r.projects.p1!.next_number).toBe(2)
    expect(r.history['ZIR-1']).toEqual([e])
  })

  it('applies only the changed fields of issue.updated and moves updated_at', () => {
    const base = withIssue()
    const e = ev('issue.updated', { status: { from: 'todo', to: 'done' }, assignee: { from: null, to: 'a1' }, labels: { from: [], to: ['bug'] } }, { issue_key: 'ZIR-1' })
    const r = applyEvent(base, e)
    expect(issue(r)).toMatchObject({ title: 'First', status: 'done', assignee_id: 'a1', labels: ['bug'], updated_at: e.at })
  })

  it('sets the pull requests of an issue from issue.updated, and a new issue has none', () => {
    const urls = ['https://github.com/o/r/pull/1', 'https://github.com/o/r/pull/2']
    expect(issue(withIssue()).pull_requests).toEqual([])
    let r = applyEvent(withIssue(), ev('issue.updated', { pull_requests: { from: [], to: urls } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).pull_requests).toEqual(urls)
    r = applyEvent(r, ev('issue.updated', { pull_requests: { from: urls, to: [urls[1]] } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).pull_requests).toEqual([urls[1]])
  })

  it('sets and clears the epic', () => {
    let r = applyEvent(withIssue(), ev('issue.updated', { epic: { from: null, to: 'e1' } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).epic_id).toBe('e1')
    r = applyEvent(r, ev('issue.updated', { epic: { from: 'e1', to: null } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).epic_id).toBeNull()
  })

  it('sets, changes and clears the due date, and an issue created before due dates has none', () => {
    expect(issue(withIssue()).due_date).toBeNull()
    expect(issue(applyEvents(EMPTY_REPLICA, [issueCreated('ZIR-1', { due_date: '2026-12-20' })])).due_date).toBe('2026-12-20')
    let r = applyEvent(withIssue(), ev('issue.updated', { due_date: { from: null, to: '2026-12-20' } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).due_date).toBe('2026-12-20')
    r = applyEvent(r, ev('issue.updated', { due_date: { from: '2026-12-20', to: '2027-01-02' } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).due_date).toBe('2027-01-02')
    r = applyEvent(r, ev('issue.updated', { due_date: { from: '2027-01-02', to: null } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).due_date).toBeNull()
  })

  it('sets, changes and clears the complexity, and an issue created before complexity has none', () => {
    expect(issue(withIssue()).complexity).toBeNull()
    expect(issue(applyEvents(EMPTY_REPLICA, [issueCreated('ZIR-1', { complexity: 'deep' })])).complexity).toBe('deep')
    let r = applyEvent(withIssue(), ev('issue.updated', { complexity: { from: null, to: 'mid' } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).complexity).toBe('mid')
    r = applyEvent(r, ev('issue.updated', { complexity: { from: 'mid', to: 'deep' } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).complexity).toBe('deep')
    r = applyEvent(r, ev('issue.updated', { complexity: { from: 'deep', to: null } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).complexity).toBeNull()
  })

  it('issue.ranked changes the rank only: not updated_at, not the history', () => {
    const base = withIssue()
    const r = applyEvent(base, ev('issue.ranked', { rank: 'a' }, { issue_key: 'ZIR-1' }))
    expect(issue(r).rank).toBe('a')
    expect(issue(r).updated_at).toBe(issue(base).updated_at)
    expect(r.history['ZIR-1']).toEqual(base.history['ZIR-1'])
    expect(r.seq).toBeGreaterThan(base.seq)
  })

  it('a comment moves updated_at and joins the history', () => {
    const base = withIssue()
    const e = ev('comment.created', { id: 'c1', body: 'hi @{a1}', mentions: ['a1'] }, { issue_key: 'ZIR-1' })
    const r = applyEvent(base, e)
    expect(issue(r).updated_at).toBe(e.at)
    expect(r.history['ZIR-1']!.at(-1)).toEqual(e)
  })

  it('pause records who and when, resume clears it', () => {
    const base = withIssue()
    const paused = ev('issue.paused', {}, { issue_key: 'ZIR-1', actor: 'u2' })
    let r = applyEvent(base, paused)
    expect(issue(r)).toMatchObject({ paused_by: 'u2', paused_at: paused.at })
    r = applyEvent(r, ev('issue.resumed', {}, { issue_key: 'ZIR-1' }))
    expect(issue(r)).toMatchObject({ paused_by: null, paused_at: null })
  })

  const choice = { type: 'choice', id: 'db', options: [{ id: '1', label: 'A', recommended: true }, { id: '2', label: 'B' }] }

  it('creates a pending request from the actor, with its blocks and app, and answers it with typed values', () => {
    const base = withIssue()
    const blocks = [{ type: 'text', text: 'Context' }, choice]
    const created = ev('request.created', { id: 'r1', to: 'u1', title: 'Pick', app: { domain: 'figma.com' }, blocks }, { issue_key: 'ZIR-1', actor: 'a1' })
    let r = applyEvent(base, created)
    expect(r.requests.r1).toEqual({ id: 'r1', issue_key: 'ZIR-1', from: 'a1', to: 'u1', title: 'Pick', app: { domain: 'figma.com' }, blocks, state: 'pending', answer: null, created_at: created.at })
    const values = { db: { type: 'choice', option: '2', label: 'B' } }
    const answered = ev('request.answered', { id: 'r1', values }, { issue_key: 'ZIR-1', actor: 'u1' })
    r = applyEvent(r, answered)
    expect(r.requests.r1).toMatchObject({ state: 'answered', answer: { values, by: 'u1', at: answered.at } })
  })

  it('answers a request in own words instead of its controls', () => {
    const base = withIssue()
    const asked = ev('request.created', { id: 'r1', to: 'u1', title: 'Pick', blocks: [choice] }, { issue_key: 'ZIR-1', actor: 'a1' })
    const r = applyEvents(base, [asked, ev('request.answered', { id: 'r1', words: 'Neither' }, { issue_key: 'ZIR-1', actor: 'u1' })])
    expect(r.requests.r1!.answer).toMatchObject({ words: 'Neither', by: 'u1' })
    expect(r.requests.r1!.answer!.values).toBeUndefined()
  })

  it('records an answer the asker took from elsewhere, and a withdrawal', () => {
    const base = withIssue()
    const ask = (id: string) => ev('request.created', { id, to: 'u1', title: 'Pick', blocks: [choice] }, { issue_key: 'ZIR-1', actor: 'a1' })
    let r = applyEvent(applyEvent(base, ask('r1')), ask('r2'))
    const values = { db: { type: 'choice', option: '2', label: 'B' } }
    const elsewhere = ev('request.resolved', { id: 'r1', outcome: 'answered_elsewhere', answer: { values }, where: 'Unai answered in chat' }, { issue_key: 'ZIR-1', actor: 'a1' })
    r = applyEvent(r, elsewhere)
    expect(r.requests.r1).toMatchObject({ state: 'answered', answer: { values, via: 'elsewhere', where: 'Unai answered in chat', by: 'a1', at: elsewhere.at } })
    const withdrawn = ev('request.resolved', { id: 'r2', outcome: 'withdrawn', reason: 'Not needed' }, { issue_key: 'ZIR-1', actor: 'a1' })
    r = applyEvent(r, withdrawn)
    expect(r.requests.r2).toMatchObject({ state: 'withdrawn', answer: null, withdrawal: { reason: 'Not needed', by: 'a1', at: withdrawn.at } })
  })

  it('ignores an event it has already seen, and keeps seq at the highest', () => {
    const e = ev('label.created', { name: 'x' })
    const once = applyEvent(EMPTY_REPLICA, e)
    expect(applyEvent(once, e)).toBe(once)
    expect(once.seq).toBe(e.seq)
  })

  it('applies local events (seq 0) without moving seq', () => {
    const base = withIssue()
    const r = applyEvent(base, { seq: 0, at: 5, actor: 'u1', kind: 'issue.updated', issue_key: 'ZIR-1', payload: { title: { from: 'First', to: 'Second' } } })
    expect(issue(r).title).toBe('Second')
    expect(r.seq).toBe(base.seq)
  })

  it('leaves unknown kinds and events for unknown issues alone', () => {
    const r = applyEvent(EMPTY_REPLICA, ev('issue.updated', { title: { from: 'a', to: 'b' } }, { issue_key: 'NOPE-1' }))
    expect(r.issues).toEqual({})
    expect(applyEvent(EMPTY_REPLICA, ev('something.new', {})).members).toEqual({})
  })
})

describe('issue.text_settled', () => {
  it('is a known kind whose event keeps the issue and mentions and advances seq', () => {
    const base = applyEvent(withIssue(), ev('issue.updated', { description: { from: '', to: 'see ZIR-2' } }, { issue_key: 'ZIR-1' }))
    expect(base.mentions).toHaveLength(1)
    const settled = ev('issue.text_settled', { field: 'description', through: base.seq, mentions: ['u1'], owners: [] }, { issue_key: 'ZIR-1' })
    const r = applyEvent(base, settled)
    expect(issue(r)).toEqual(issue(base))
    expect(r.mentions).toEqual(base.mentions)
    expect(r.seq).toBe(settled.seq)
  })
})

describe('mergeHistory', () => {
  it('merges loaded events with the ones that arrived live, once each, in order', () => {
    const a = issueCreated()
    const b = ev('comment.created', { id: 'c1', body: 'x', mentions: [] }, { issue_key: 'ZIR-1' })
    const c = ev('comment.created', { id: 'c2', body: 'y', mentions: [] }, { issue_key: 'ZIR-1' })
    const live = applyEvents(EMPTY_REPLICA, [a, c])
    const r = mergeHistory(live, 'ZIR-1', [a, b])
    expect(r.history['ZIR-1']!.map((e) => e.seq)).toEqual([a.seq, b.seq, c.seq])
  })

  it('takes the fetched event over the live one with the same seq: the server has folded the run it ends', () => {
    const live = ev('issue.updated', { description: { from: 'Hey', to: 'Hey you' } }, { issue_key: 'ZIR-1' })
    const folded = { ...live, payload: { description: { from: '', to: 'Hey you' } } }
    const r = mergeHistory(applyEvents(EMPTY_REPLICA, [live]), 'ZIR-1', [folded])
    expect(r.history['ZIR-1']).toEqual([folded])
  })
})

describe('fromSnapshot', () => {
  it('indexes every collection and takes the seq', () => {
    const snap: Snapshot = {
      seq: 42,
      members: [{ id: 'u1', kind: 'human', name: 'U', short: 'U', avatar: 'U', email: null, role: null, created_at: 1, revoked_at: null }],
      projects: [{ id: 'p1', key: 'ZIR', name: 'Z', next_number: 2, created_at: 1 }],
      epics: [{ id: 'e1', project_id: 'p1', name: 'E', description: '', created_at: 1 }],
      labels: ['bug'],
      issues: [issue(withIssue())],
      requests: [{ id: 'r1', issue_key: 'ZIR-1', from: 'a1', to: 'u1', title: 't', state: 'pending', created_at: 5 }],
    }
    const r = fromSnapshot(snap)
    expect(r.seq).toBe(42)
    expect(Object.keys(r.issues)).toEqual(['ZIR-1'])
    expect(r.requests.r1).toMatchObject({ blocks: [], answer: null })
    expect(r.members.u1!.name).toBe('U')
  })

  it('accepts a snapshot from a server that has no requests yet', () => {
    const r = fromSnapshot({ seq: 1, members: [], projects: [], epics: [], labels: [], issues: [] })
    expect(r.requests).toEqual({})
  })
})

describe('claims', () => {
  const claimed = (payload: object = {}, extra: Partial<LogEvent> = {}) =>
    ev('issue.claimed', { member: 'a1', session: 's1', label: 'PM chat', expires_at: 5_000_000, ...payload }, { issue_key: 'ZIR-1', actor: 'a1', ...extra })
  const released = (reason = 'released') => ev('issue.released', { member: 'a1', reason }, { issue_key: 'ZIR-1', actor: 'u1' })

  it('shows the claim with the event time as its last renewal, and leaves updated_at alone', () => {
    const before = withIssue()
    const e = claimed()
    const r = applyEvent(before, e)
    expect(issue(r).claim).toEqual({ member: 'a1', session: 's1', label: 'PM chat', url: null, expires_at: 5_000_000, renewed_at: e.at })
    expect(issue(r).updated_at).toBe(issue(before).updated_at)
    expect(r.history['ZIR-1']).toHaveLength(2)
  })

  it('renews in place and shows the new expiry', () => {
    let r = applyEvent(withIssue(), claimed())
    const e = claimed({ expires_at: 9_000_000 })
    r = applyEvent(r, e)
    expect(issue(r).claim).toMatchObject({ expires_at: 9_000_000, renewed_at: e.at })
  })

  it('shows the url the event carries', () => {
    const r = applyEvent(withIssue(), claimed({ url: 'hermes://open/abc?profile=p' }))
    expect(issue(r).claim?.url).toBe('hermes://open/abc?profile=p')
  })

  it('drops the claim on a release, whatever the reason', () => {
    const before = withIssue()
    const r = applyEvents(before, [claimed(), released('done')])
    expect(issue(r).claim).toBeNull()
    expect(issue(r).updated_at).toBe(issue(before).updated_at)
  })

  it('drops the claim as soon as the issue moves to Done or Canceled, before the release arrives', () => {
    for (const to of ['done', 'canceled']) {
      let r = applyEvent(withIssue(), claimed())
      r = applyEvent(r, ev('issue.updated', { status: { from: 'todo', to } }, { issue_key: 'ZIR-1' }))
      expect(issue(r).claim).toBeNull()
    }
    let r = applyEvent(withIssue(), claimed())
    r = applyEvent(r, ev('issue.updated', { status: { from: 'todo', to: 'in_review' } }, { issue_key: 'ZIR-1' }))
    expect(issue(r).claim).not.toBeNull()
  })

  it('takes the claim from a snapshot', () => {
    const claim = { member: 'a1', session: 's1', label: null, url: null, expires_at: 5, renewed_at: 1 }
    const r = fromSnapshot({ seq: 3, members: [], projects: [], epics: [], labels: [], issues: [{ ...issue(withIssue()), claim }] })
    expect(issue(r).claim).toEqual(claim)
  })
})

describe('issue links', () => {
  const base = () =>
    applyEvents(EMPTY_REPLICA, [
      ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      issueCreated('ZIR-1'),
      issueCreated('ZIR-2', { number: 2 }),
      issueCreated('ZIR-3', { number: 3 }),
    ])
  const linked = (kind: string, from: string, to: string) => ev('issue.linked', { kind, from, to }, { issue_key: from })
  const unlinked = (kind: string, from: string, to: string) => ev('issue.unlinked', { kind, from, to }, { issue_key: from })

  it('a link is held once and goes when it is unlinked', () => {
    let r = applyEvents(base(), [linked('blocks', 'ZIR-1', 'ZIR-2'), linked('blocks', 'ZIR-1', 'ZIR-2')])
    expect(r.links).toEqual([{ kind: 'blocks', from: 'ZIR-1', to: 'ZIR-2' }])
    r = applyEvent(r, unlinked('blocks', 'ZIR-1', 'ZIR-2'))
    expect(r.links).toEqual([])
  })

  it('a link joins the history of both issues, and the issue it was not written from has it once', () => {
    const start = base()
    const e = linked('parent', 'ZIR-1', 'ZIR-2')
    const r = applyEvent(start, e)
    expect(r.history['ZIR-1']!.at(-1)).toEqual(e)
    expect(r.history['ZIR-2']!.at(-1)).toEqual(e)
    expect(r.history['ZIR-3']!.at(-1)).not.toEqual(e)
    expect(mergeHistory(r, 'ZIR-2', [e]).history['ZIR-2']!.filter((x) => x.seq === e.seq)).toHaveLength(1)
  })

  it('a link does not count as an edit of the issue', () => {
    const before = base()
    expect(issue(applyEvent(before, linked('relates', 'ZIR-1', 'ZIR-2')), 'ZIR-1').updated_at).toBe(issue(before, 'ZIR-1').updated_at)
  })

  it('deleting an issue takes its links and mentions, and deleting a project does too', () => {
    let r = applyEvents(base(), [
      linked('blocks', 'ZIR-1', 'ZIR-2'),
      linked('parent', 'ZIR-3', 'ZIR-1'),
      ev('issue.updated', { description: { from: '', to: 'see ZIR-2' } }, { issue_key: 'ZIR-3' }),
    ])
    expect(r.mentions).toHaveLength(1)
    const deleted = applyEvent(r, ev('issue.deleted', { key: 'ZIR-2' }, { issue_key: 'ZIR-2' }))
    expect(deleted.links).toEqual([{ kind: 'parent', from: 'ZIR-3', to: 'ZIR-1' }])
    expect(deleted.mentions).toEqual([])
    r = applyEvent(r, ev('project.deleted', { id: 'p1', key: 'ZIR', name: 'Zirkular', issues: 3 }))
    expect(r.links).toEqual([])
    expect(r.mentions).toEqual([])
  })
})

describe('mentions', () => {
  const base = () =>
    applyEvents(EMPTY_REPLICA, [issueCreated('ZIR-1'), issueCreated('ZIR-2', { number: 2 }), issueCreated('ZIR-3', { number: 3 })])

  it('a description that names an issue is a mention of it, by whoever wrote it, then and no longer when the key goes', () => {
    let r = applyEvent(base(), ev('issue.updated', { description: { from: '', to: 'Follows ZIR-1 and ZIR-3' } }, { issue_key: 'ZIR-2', actor: 'u2' }))
    expect(r.mentions.map((m) => [m.from, m.to, m.comment_id, m.actor])).toEqual([
      ['ZIR-2', 'ZIR-1', null, 'u2'],
      ['ZIR-2', 'ZIR-3', null, 'u2'],
    ])
    const at = r.mentions[0]!.at
    r = applyEvent(r, ev('issue.updated', { description: { from: 'x', to: 'Follows ZIR-1 only, and ZIR-2' } }, { issue_key: 'ZIR-2', actor: 'u3' }))
    expect(r.mentions.map((m) => [m.from, m.to, m.at === at])).toEqual([['ZIR-2', 'ZIR-1', true]])
  })

  it('an issue created with a description, and a comment, are mentions too; a comment says which', () => {
    let r = applyEvent(base(), ev('issue.created', { project_id: 'p1', number: 4, title: 'T', description: 'about ZIR-1', status: 'todo', rank: 'a' }, { issue_key: 'ZIR-4' }))
    r = applyEvent(r, ev('comment.created', { id: 'c1', body: 'also ZIR-1, not ZIR-3x', mentions: [] }, { issue_key: 'ZIR-2', actor: 'u2' }))
    expect(r.mentions.map((m) => [m.from, m.to, m.comment_id])).toEqual([
      ['ZIR-4', 'ZIR-1', null],
      ['ZIR-2', 'ZIR-1', 'c1'],
    ])
  })

  it('an issue naming itself is not a mention', () => {
    const r = applyEvent(base(), ev('comment.created', { id: 'c1', body: 'ZIR-1', mentions: [] }, { issue_key: 'ZIR-1' }))
    expect(r.mentions).toEqual([])
  })

  it('a snapshot brings the links and mentions the server holds', () => {
    const snap = { seq: 5, members: [], projects: [], epics: [], labels: [], issues: [], links: [{ kind: 'relates', from: 'A-1', to: 'A-2' }], mentions: [{ from: 'A-1', to: 'A-2', comment_id: null, actor: 'u1', at: 3 }] } as unknown as Snapshot
    const r = fromSnapshot(snap)
    expect(r.links).toHaveLength(1)
    expect(r.mentions).toHaveLength(1)
  })
})

describe('agent access', () => {
  const projects = () =>
    applyEvents(EMPTY_REPLICA, [
      ev('project.created', { id: 'pp', key: 'ANA', name: 'Ana', owner_id: 'u1' }),
      ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
    ])

  it('opens a new shared project to every agent and a personal one to none', () => {
    const r = projects()
    expect(r.projects.p1).toMatchObject({ agent_access: 'all' })
    expect(r.projects.pp).toMatchObject({ agent_access: 'selected' })
  })

  it('takes the mode and the list a project is given, and drops the list once it is open to all', () => {
    let r = applyEvent(projects(), ev('project.agent_access', { id: 'p1', key: 'ZIR', access: 'selected', agents: ['a1', 'a2'] }))
    expect(r.projects.p1).toMatchObject({ agent_access: 'selected', agents: ['a1', 'a2'] })
    r = applyEvent(r, ev('project.agent_removed', { id: 'p1', key: 'ZIR', member: 'a1' }))
    expect(r.projects.p1!.agents).toEqual(['a2'])
    r = applyEvents(r, [
      ev('project.agent_invited', { id: 'p1', key: 'ZIR', member: 'a1' }),
      ev('project.agent_access', { id: 'p1', key: 'ZIR', access: 'all', agents: [] }),
    ])
    expect(r.projects.p1!.agent_access).toBe('all')
    expect(r.projects.p1!.agents ?? []).toEqual([])
  })

  it('reads the mode from a snapshot', () => {
    const r = fromSnapshot({
      seq: 4,
      members: [],
      projects: [{ id: 'p1', key: 'ZIR', name: 'Zirkular', next_number: 1, created_at: 1, agent_access: 'selected', agents: ['a1'] }],
      epics: [],
      labels: [],
      issues: [],
    })
    expect(r.projects.p1).toMatchObject({ agent_access: 'selected', agents: ['a1'] })
  })
})

describe('files on issues', () => {
  const file = (id: string, key = 'ZIR-1', extra: object = {}) => ({
    id,
    issue_key: key,
    name: `${id}.png`,
    size: 70,
    type: 'image/png',
    sha256: 'f'.repeat(64),
    by: 'u1',
    at: 1_500,
    ...extra,
  })
  const added = (id: string, key = 'ZIR-1', extra: object = {}) => ev('file.added', file(id, key, extra), { issue_key: key })

  it.each(['file.added', 'file.removed', 'file.restored'])('%s moves the updated_at of its issue, as the server does', (kind) => {
    const before = applyEvent(withIssue(), added('a_1'))
    const e = ev(kind, file('a_1'), { issue_key: 'ZIR-1' })
    expect(applyEvent(before, e).issues['ZIR-1']!.updated_at).toBe(e.at)
  })

  it('shows a file once it is added, and lists the event in the issue history', () => {
    const r = applyEvent(withIssue(), added('a_1'))
    expect(r.files['a_1']).toEqual(file('a_1'))
    expect(r.history['ZIR-1']!.map((e) => e.kind)).toEqual(['issue.created', 'file.added'])
  })

  it('takes a removed file away, and puts it back when it is restored', () => {
    let r = applyEvents(withIssue(), [added('a_1'), added('a_2')])
    r = applyEvent(r, ev('file.removed', file('a_1'), { issue_key: 'ZIR-1' }))
    expect(Object.keys(r.files)).toEqual(['a_2'])
    r = applyEvent(r, ev('file.restored', file('a_1'), { issue_key: 'ZIR-1' }))
    expect(Object.keys(r.files).sort()).toEqual(['a_1', 'a_2'])
    expect(r.history['ZIR-1']!.map((e) => e.kind).slice(-2)).toEqual(['file.removed', 'file.restored'])
  })

  it('a comment that names files takes them: they now belong to it', () => {
    let r = applyEvents(withIssue(), [added('a_1'), added('a_2')])
    r = applyEvent(r, ev('comment.created', { id: 'c1', body: 'here', mentions: [], attachments: ['a_1'] }, { issue_key: 'ZIR-1' }))
    expect(r.files['a_1']!.comment_id).toBe('c1')
    expect(r.files['a_2']!.comment_id).toBeUndefined()
  })

  it('a file restored after it left a comment is still on that comment', () => {
    let r = applyEvents(withIssue(), [added('a_1', 'ZIR-1', { comment_id: 'c1' })])
    r = applyEvent(r, ev('file.removed', file('a_1', 'ZIR-1', { comment_id: 'c1' }), { issue_key: 'ZIR-1' }))
    r = applyEvent(r, ev('file.restored', file('a_1', 'ZIR-1', { comment_id: 'c1' }), { issue_key: 'ZIR-1' }))
    expect(r.files['a_1']!.comment_id).toBe('c1')
  })

  it('reads the files of a snapshot, and an old snapshot has none', () => {
    const snapshot: Snapshot = { seq: 3, members: [], projects: [], epics: [], labels: [], issues: [], files: [file('a_1')] }
    expect(Object.keys(fromSnapshot(snapshot).files)).toEqual(['a_1'])
    const { files: _none, ...old } = snapshot
    expect(fromSnapshot(old).files).toEqual({})
  })

  it('a deleted issue takes its files, and its restore brings them back', () => {
    let r = applyEvents(EMPTY_REPLICA, [issueCreated('ZIR-1'), issueCreated('ZIR-2'), added('a_1'), added('a_2', 'ZIR-2')])
    const was = { issue: issue(r), requests: [], links: [], mentions: [], files: [{ seq: 9, ...file('a_1') }] }
    r = applyEvent(r, ev('issue.deleted', { key: 'ZIR-1', title: 'First', project_id: 'p1' }, { issue_key: 'ZIR-1' }))
    expect(Object.keys(r.files)).toEqual(['a_2'])
    r = applyEvent(r, ev('issue.restored', was, { issue_key: 'ZIR-1' }))
    expect(r.files['a_1']).toEqual(file('a_1'))
  })

  it('a deleted project takes the files of its issues, and its restore brings them back', () => {
    const project = { id: 'p1', key: 'ZIR', name: 'Zirkular', next_number: 3, created_at: 900 }
    let r = applyEvents(EMPTY_REPLICA, [
      ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      ev('project.created', { id: 'p2', key: 'OTH', name: 'Other' }),
      issueCreated('ZIR-1'),
      issueCreated('OTH-1', { project_id: 'p2' }),
      added('a_1'),
      added('a_2', 'OTH-1'),
    ])
    const slice = { issue: issue(r), requests: [], links: [], mentions: [], files: [{ seq: 9, ...file('a_1') }] }
    r = applyEvent(r, ev('project.deleted', { id: 'p1', key: 'ZIR', name: 'Zirkular', issues: 1 }))
    expect(Object.keys(r.files)).toEqual(['a_2'])
    r = applyEvent(r, ev('project.restored', { id: 'p1', project, epics: [], issues: [slice] }))
    expect(Object.keys(r.files).sort()).toEqual(['a_1', 'a_2'])
  })
})

describe('recurrences', () => {
  const definition = {
    id: 'rec1',
    project_id: 'p1',
    text: 'every weekday at 9',
    rule: 'FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0',
    rule_kind: 'rrule',
    sentence: 'Every weekday at 09:00',
    tz: 'Europe/Madrid',
    starts_at: 900,
    template: { title: 'Daily report', description: '', labels: [], assignee_id: 'u1', epic_id: null, complexity: null },
    paused: false,
    maker_id: 'u1',
    created_at: 900,
    updated_at: 900,
  }
  const base = () => applyEvents(EMPTY_REPLICA, [ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }), issueCreated('ZIR-1')])

  it('keeps a new recurrence as defined, and the issue it was made from becomes its first copy', () => {
    const r = applyEvent(base(), ev('recurrence.created', { ...definition, from_issue: 'ZIR-1' }))
    expect(r.recurrences.rec1).toEqual(definition)
    expect(issue(r).recurrence_id).toBe('rec1')
  })

  it('changes the rule, a template field and the pause from recurrence.updated, and stamps the time', () => {
    let r = applyEvent(base(), ev('recurrence.created', definition))
    r = applyEvent(
      r,
      ev('recurrence.updated', {
        id: 'rec1',
        text: { from: 'every weekday at 9', to: 'every monday' },
        rule: { from: definition.rule, to: 'FREQ=WEEKLY;BYDAY=MO' },
        sentence: { from: definition.sentence, to: 'Every Monday at 00:00' },
        title: { from: 'Daily report', to: 'Weekly report' },
        assignee_id: { from: 'u1', to: null },
        labels: { from: [], to: ['ops'] },
        paused: { from: false, to: true },
      }),
    )
    expect(r.recurrences.rec1).toMatchObject({
      text: 'every monday',
      rule: 'FREQ=WEEKLY;BYDAY=MO',
      sentence: 'Every Monday at 00:00',
      tz: 'Europe/Madrid',
      paused: true,
      template: { title: 'Weekly report', assignee_id: null, labels: ['ops'], description: '' },
    })
    expect(r.recurrences.rec1!.updated_at).toBeGreaterThan(900)
  })

  it('a deleted recurrence goes, and comes back as it was', () => {
    let r = applyEvent(base(), ev('recurrence.created', definition))
    r = applyEvent(r, ev('recurrence.deleted', definition))
    expect(r.recurrences).toEqual({})
    r = applyEvent(r, ev('recurrence.restored', definition))
    expect(r.recurrences.rec1).toEqual(definition)
  })

  it('a copy carries its recurrence and the period it stands for', () => {
    const r = applyEvent(base(), issueCreated('ZIR-2', { number: 2, recurrence_id: 'rec1', occurrence_at: 1_797_926_400_000 }))
    expect(issue(r, 'ZIR-2')).toMatchObject({ recurrence_id: 'rec1', occurrence_at: 1_797_926_400_000 })
    expect(issue(r).recurrence_id).toBeUndefined()
  })

  it('a snapshot brings the recurrences without what the server computes when it reads', () => {
    const snap = { seq: 5, members: [], projects: [], epics: [], labels: [], issues: [], recurrences: [{ ...definition, open_copy: null, next_at: 1, queued: 0, ended: false }] } as unknown as Snapshot
    expect(fromSnapshot(snap).recurrences).toEqual({ rec1: definition })
  })

  it.each(['recurrence.created', 'recurrence.updated', 'recurrence.deleted', 'recurrence.restored'])('knows %s', (kind) => {
    expect(isKnownKind(kind)).toBe(true)
  })
})
