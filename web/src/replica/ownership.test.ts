import { describe, expect, it } from 'vitest'
import { dropRefusal, lockOwner, mayMoveTo, ownedMessage } from './ownership'
import type { Issue, Member, Replica } from './types'

const member = (id: string, kind: Member['kind'], name: string) => ({ id, kind, name, short: name }) as Member
const world = (assignee: string | null) =>
  ({
    members: { h1: member('h1', 'human', 'Unai'), a1: member('a1', 'agent', 'Tenex'), a2: member('a2', 'agent', 'Forge') },
    issues: { 'ZIR-1': { key: 'ZIR-1', status: 'todo', assignee_id: assignee } },
  }) as unknown as Replica
const issue = (r: Replica) => r.issues['ZIR-1'] as Issue

describe('ownership', () => {
  it('locks an agent-assigned issue for everyone but the agent', () => {
    const r = world('a1')
    expect(lockOwner(r, issue(r), 'h1')?.name).toBe('Tenex')
    expect(lockOwner(r, issue(r), 'a2')?.name).toBe('Tenex')
    expect(lockOwner(r, issue(r), 'a1')).toBeNull()
  })

  it('leaves unassigned and human-assigned issues alone', () => {
    expect(lockOwner(world(null), issue(world(null)), 'h1')).toBeNull()
    expect(lockOwner(world('h1'), issue(world('h1')), 'a2')).toBeNull()
  })

  it('lets a locked issue stay in its status or go to Backlog, nothing else', () => {
    const r = world('a1')
    expect(mayMoveTo(r, issue(r), 'h1', 'todo')).toBe(true)
    expect(mayMoveTo(r, issue(r), 'h1', 'backlog')).toBe(true)
    expect(mayMoveTo(r, issue(r), 'h1', 'in_review')).toBe(false)
    expect(mayMoveTo(r, issue(r), 'a1', 'in_review')).toBe(true)
    expect(mayMoveTo(r, issue(r), 'h1', 'waiting')).toBe(false)
    expect(mayMoveTo(r, issue(r), 'a1', 'waiting')).toBe(true)
  })

  it('says what the server says', () => {
    expect(ownedMessage('Tenex')).toBe('Assigned to Tenex. Only Tenex moves it; you can move it to Backlog.')
  })

  it('says why a drop is refused, and nothing where it is allowed', () => {
    const r = world('a1')
    expect(dropRefusal(r, issue(r), 'h1', 'in_review')).toBe('Assigned to Tenex · Backlog only')
    expect(dropRefusal(r, issue(r), 'h1', 'backlog')).toBeNull()
    expect(dropRefusal(r, issue(r), 'h1', 'todo')).toBeNull()
    expect(dropRefusal(r, issue(r), 'a1', 'in_review')).toBeNull()
  })
})
