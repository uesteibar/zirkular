import { describe, expect, it } from 'vitest'
import { EMPTY_REPLICA, type Issue, type Member, type Project, type Replica } from '../replica/types'
import { paletteResults, paletteSections, PALETTE_ISSUES } from './paletteItems'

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
    expect(paletteResults(r, 'epic', null, 'p').commands.map((c) => c.id)).toEqual(['archived-epics', 'create-epic'])
  })

  it('lists the pages on an empty finder, and keeps the rest for something typed', () => {
    const ids = paletteResults(replica([]), '', null, 'p', 'me').commands.map((c) => c.id)
    expect(ids).toEqual(['decisions', 'inbox', 'pulse', 'my', 'projects', 'all', 'members', 'new-issue', 'new-project', 'connect', 'create-epic'])
  })

  const found = (q: string, projectId: string | null = null) => paletteResults(replica([]), q, null, projectId, 'me').commands

  it.each([
    ['all projects', 'all', '/all'],
    ['daily', 'daily', '/my'],
    ['profile', 'profile', '/member/me'],
    ['workspace settings', 'settings', '/settings'],
    ['notification', 'notification-settings', '/member/me#notifications'],
    ['device', 'device-settings', '/member/me#devices'],
    ['roles', 'members-roles', '/settings#people'],
  ])('finds the page "%s" and leads to it', (query, id, to) => {
    const [command, ...others] = found(query)
    expect(others).toEqual([])
    expect(command!.id).toBe(id)
    expect(command!.to!()).toBe(to)
  })

  it('lists the three settings areas for "settings"', () => {
    expect(found('settings').map((c) => c.id)).toEqual(['settings', 'notification-settings', 'device-settings'])
  })

  it('offers the recurring issues and archived epics of the project it is in, and none outside one', () => {
    expect(found('recurring')).toEqual([])
    expect(found('archived')).toEqual([])
    expect([...found('recurring', 'p'), ...found('archived', 'p')].map((c) => c.to!())).toEqual(['/project/p/recurring', '/project/p/archived'])
  })

  it('offers Delete issue only while an issue is open', () => {
    const r = replica([issue(1, 'Fix login', 1)])
    expect(paletteResults(r, 'delete').commands).toEqual([])
    expect(paletteResults(r, 'delete', 'ZIR-1').commands.map((c) => c.id)).toEqual(['delete-issue'])
    expect(paletteResults(r, 'delete', 'ZIR-7').commands).toEqual([])
  })

  it('filters commands by their label', () => {
    expect(paletteResults(replica([]), 'members').commands.map((c) => c.id)).toEqual(['members', 'members-roles'])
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

describe('projects in the palette', () => {
  const project = (id: string, key: string, name: string, created: number, owner?: string): Project => ({
    id,
    key,
    name,
    next_number: 1,
    created_at: created,
    owner_id: owner,
  })
  const projects = [project('old', 'WEB', 'Website', 1), project('new', 'APP', 'Mobile web app', 3), project('mine', 'ANE', 'Ane web notes', 2, 'u1')]
  const r: Replica = { ...replica([issue(1, 'Web login', 1)]), projects: Object.fromEntries(projects.map((p) => [p.id, p])) }
  const found = (q: string) => paletteResults(r, q, null, null, 'u1').projects.map((p) => p.id)

  it('matches a part of the name or of the key, whatever the case', () => {
    expect(found('SITE')).toEqual(['old'])
    expect(found('ap')).toEqual(['new'])
  })

  it('lists none until something is typed', () => {
    expect(found('')).toEqual([])
    expect(found('  ')).toEqual([])
  })

  it('puts the personal project first, then the oldest', () => {
    expect(found('web')).toEqual(['mine', 'old', 'new'])
  })

  it('groups commands, then projects, then issues, then members', () => {
    const all: Replica = { ...r, members: { u2: member('u2', 'Webster') } }
    const titles = (q: string) => paletteSections(paletteResults(all, q, null, null, 'u1')).map((s) => s.title)
    expect(titles('web')).toEqual(['Projects', 'Issues', 'Members'])
    expect(titles('e')).toEqual(['Commands', 'Projects', 'Issues', 'Members'])
    expect(titles('login')).toEqual(['Issues'])
  })
})
