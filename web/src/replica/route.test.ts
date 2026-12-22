import { describe, expect, it } from 'vitest'
import { KIND } from './reducer'
import { routeEvents, type Place } from './route'
import type { LogEvent, Member } from './types'

const ada = { id: 'ada', name: 'Ada', revoked_at: null } as Member
const leo = { id: 'leo', name: 'Leo', revoked_at: null } as Member
const place: Place = { id: 'w-home', slug: 'home', mine: ['home', 'lab'], me: 'ada' }
const members = { ada, leo }

let seq = 0
const event = (kind: string, workspace: string | null | undefined, payload: object = {}): LogEvent => ({
  seq: ++seq,
  at: seq,
  actor: 'ada',
  kind,
  issue_key: null,
  payload,
  ...(workspace === undefined ? {} : { workspace }),
})
const route = (...events: LogEvent[]) => routeEvents(events, place, members)

describe('one stream for every workspace, one replica on screen', () => {
  it('gives the replica the events of its own workspace', () => {
    const e = event(KIND.issueCreated, 'home')
    expect(route(e)).toEqual({ events: [e], reload: false })
  })

  // The same key can be in both: applied here, it would change the wrong issue.
  it('keeps the events of another workspace out of it', () => {
    expect(route(event(KIND.issueUpdated, 'lab'))).toEqual({ events: [], reload: false })
  })

  it('takes an event of no workspace, and one from a server that names none', () => {
    const mine = event(KIND.notificationsUpdated, null)
    const older = event(KIND.issueUpdated, undefined)
    expect(route(mine, older)).toEqual({ events: [mine, older], reload: false })
  })

  // Read after a rename, even an old event has the new slug: it may be this workspace's.
  it('reads the workspace again on a slug that none of mine has', () => {
    expect(route(event(KIND.issueUpdated, 'casa'))).toEqual({ events: [], reload: true })
  })
})

describe('members', () => {
  it('reads the workspace again when someone new comes in: the event says only who', () => {
    expect(route(event(KIND.memberJoined, null, { id: 'eve' }), event(KIND.workspaceMemberAdded, 'home', { id: 'w-home', member: 'eve' }))).toEqual({
      events: [],
      reload: true,
    })
  })

  it('reads it again when I come back in: what I missed is not in the log I can see', () => {
    expect(route(event(KIND.workspaceMemberAdded, 'home', { id: 'w-home', member: 'ada' })).reload).toBe(true)
  })

  it('brings back someone it holds as gone, without a read', () => {
    const e = event(KIND.workspaceMemberAdded, 'home', { id: 'w-home', member: 'leo' })
    expect(route(e)).toEqual({ events: [e], reload: false })
  })

  it('does not show who joined only another workspace', () => {
    const joined = event(KIND.memberJoined, null, { id: 'eve' })
    expect(route(joined, event(KIND.workspaceMemberAdded, 'lab', { id: 'w-lab', member: 'eve' }))).toEqual({ events: [], reload: false })
  })
})

describe('a transfer', () => {
  // The event names the workspace the project is in now, so its ids decide and not its slug.
  it('takes the project out of the workspace it left', () => {
    const e = event(KIND.projectTransferred, 'lab', { id: 'p1', from: 'w-home', to: 'w-lab' })
    expect(route(e)).toEqual({ events: [e], reload: false })
  })

  it('reads the workspace it came to again', () => {
    expect(route(event(KIND.projectTransferred, 'home', { id: 'p1', from: 'w-lab', to: 'w-home' }))).toEqual({ events: [], reload: true })
  })

  it('between two other workspaces is nothing here', () => {
    expect(route(event(KIND.projectTransferred, 'lab', { id: 'p1', from: 'w-other', to: 'w-lab' }))).toEqual({ events: [], reload: false })
  })
})

// Being out of a workspace takes its slug off my list, so it must not read as a rename.
it.each([KIND.workspaceDeleted, KIND.workspaceMemberRemoved])('%s of a workspace that is no longer mine reads nothing again', (kind) => {
  expect(route(event(kind, 'old', { id: 'w-old', member: 'ada' }))).toEqual({ events: [], reload: false })
})
