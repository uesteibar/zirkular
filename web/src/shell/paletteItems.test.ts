import { describe, expect, it } from 'vitest'
import { EMPTY_REPLICA, type Issue, type Member, type Replica } from '../replica/types'
import { paletteResults, PALETTE_ISSUES } from './paletteItems'

const issue = (n: number, title: string, updated: number): Issue => ({
  key: `ZIR-${n}`,
  project_id: 'p',
  number: n,
  epic_id: null,
  title,
  description: '',
  status: 'todo',
  assignee_id: null,
  due_date: null,
  complexity: null,
  labels: [],
  pull_requests: [],
  rank: 'V',
  creator_id: 'u',
  created_at: 0,
  updated_at: updated,
  paused_by: null,
  paused_at: null,
  claim: null,
})
const member = (id: string, name: string, revoked: number | null = null): Member => ({
  id,
  kind: 'human',
  name,
  short: name,
  avatar: 'X',
  email: null,
  role: 'Member',
  created_at: 0,
  revoked_at: revoked,
})
const replica = (issues: Issue[], members: Member[] = []): Replica => ({
  ...EMPTY_REPLICA,
  issues: Object.fromEntries(issues.map((i) => [i.key, i])),
  members: Object.fromEntries(members.map((m) => [m.id, m])),
})

describe('paletteResults', () => {
  it('lists the most recently updated issues first and caps the idle list', () => {
    const r = replica(Array.from({ length: 9 }, (_, n) => issue(n + 1, `Issue ${n}`, n)))
    const { issues } = paletteResults(r, '')
    expect(issues).toHaveLength(PALETTE_ISSUES)
    expect(issues[0]!.key).toBe('ZIR-9')
  })

  it('finds issues by key or title, and members only once something is typed', () => {
    const r = replica([issue(1, 'Fix login', 1), issue(2, 'Board', 2)], [member('m1', 'Ane'), member('m2', 'Gone', 5)])
    expect(paletteResults(r, '').members).toEqual([])
    expect(paletteResults(r, 'login').issues.map((i) => i.key)).toEqual(['ZIR-1'])
    expect(paletteResults(r, 'zir-2').issues.map((i) => i.key)).toEqual(['ZIR-2'])
    expect(paletteResults(r, 'an').members.map((m) => m.id)).toEqual(['m1'])
  })

  it('offers the edit commands only while an issue is open', () => {
    const r = replica([issue(1, 'Fix login', 1)])
    expect(paletteResults(r, 'edit').commands).toEqual([])
    expect(paletteResults(r, 'edit', 'ZIR-1').commands.map((c) => c.id)).toEqual(['edit-title', 'edit-description'])
  })

  it('offers Add sub-issue only while an issue is open', () => {
    const r = replica([issue(1, 'Fix login', 1)])
    expect(paletteResults(r, 'sub-issue').commands).toEqual([])
    expect(paletteResults(r, 'sub-issue', 'ZIR-1').commands.map((c) => c.id)).toEqual(['add-sub-issue'])
  })

  it('offers Create epic only inside a project', () => {
    const r = replica([])
    expect(paletteResults(r, 'epic').commands).toEqual([])
    expect(paletteResults(r, 'epic', null, 'p').commands.map((c) => c.id)).toEqual(['create-epic'])
  })

  it('offers Delete issue only while an issue is open', () => {
    const r = replica([issue(1, 'Fix login', 1)])
    expect(paletteResults(r, 'delete').commands).toEqual([])
    expect(paletteResults(r, 'delete', 'ZIR-1').commands.map((c) => c.id)).toEqual(['delete-issue'])
    expect(paletteResults(r, 'delete', 'ZIR-7').commands).toEqual([])
  })

  it('filters commands by their label', () => {
    expect(paletteResults(replica([]), 'members').commands.map((c) => c.id)).toEqual(['members'])
  })

  it('can take the user to Projects and start a new project', () => {
    const ids = (q: string) => paletteResults(replica([]), q).commands.map((c) => c.id)
    expect(ids('go to projects')).toEqual(['projects'])
    expect(ids('create project')).toEqual(['new-project'])
  })
})

describe('the palette entries of the Inbox', () => {
  it('offers each segment by its own name and shortcut', () => {
    const { commands } = paletteResults(replica([]), '')
    expect(commands.filter((c) => c.hint === 'G D' || c.hint === 'G I').map((c) => [c.label, c.hint])).toEqual([
      ['Go to Decisions', 'G D'],
      ['Go to Mentions', 'G I'],
    ])
  })
})
