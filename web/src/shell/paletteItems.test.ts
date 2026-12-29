import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { EMPTY_REPLICA, type Issue, type Member, type Project, type Replica, type View } from '../replica/types'
import { NOTHING_WAITING, paletteResults, paletteSections, PALETTE_ISSUES, selectedAt } from './paletteItems'
import { path } from './routes'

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
    expect(paletteResults(r, 'epic', null, 'p').commands.map((c) => c.id)).toEqual(['create-epic', 'epics'])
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

  it('offers the recurring issues and epics of the project it is in, and none outside one', () => {
    expect(found('recurring')).toEqual([])
    expect(found('epics')).toEqual([])
    expect([...found('recurring', 'p'), ...found('epics', 'p')].map((c) => c.to!())).toEqual(['/project/p/recurring', '/project/p/epics'])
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
    expect(ids('go to projects')).toEqual(['projects', 'all'])
    expect(ids('create project')).toEqual(['new-project'])
  })
})

describe('the keyboard shortcuts command', () => {
  it('is offered once something is typed', () => {
    const r = replica([])
    expect(paletteResults(r, '').commands.map((c) => c.id)).not.toContain('shortcuts')
    expect(paletteResults(r, 'shortcut').commands.map((c) => c.id)).toEqual(['shortcuts'])
  })

  it('is not offered on a phone', () => {
    expect(paletteResults(replica([]), 'shortcut', null, null, '', NOTHING_WAITING, true).commands).toEqual([])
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

  it('puts the best match first, and keeps the personal project then the oldest among those that match alike', () => {
    expect(found('web')).toEqual(['old', 'mine', 'new'])
  })

  it('groups commands, then projects, then issues, then members', () => {
    const all: Replica = { ...r, members: { u2: member('u2', 'Webster') } }
    const titles = (q: string) => paletteSections(paletteResults(all, q, null, null, 'u1')).map((s) => s.title)
    expect(titles('web')).toEqual(['Projects', 'Issues', 'Members'])
    expect(titles('e')).toEqual(['Commands', 'Projects', 'Issues', 'Members'])
    expect(titles('login')).toEqual(['Issues'])
  })
})

describe('what waits for you', () => {
  const waiting = (decisions: number, mentions: number) => ({ decisions, mentions })
  const rows = (q: string, w: { decisions: number; mentions: number }) =>
    paletteResults(replica([]), q, null, null, 'me', w).waiting.map((row) => row.label)

  it.each([
    [{ decisions: 0, mentions: 0 }, []],
    [{ decisions: 1, mentions: 0 }, ['1 open decision']],
    [{ decisions: 2, mentions: 0 }, ['2 open decisions']],
    [{ decisions: 0, mentions: 1 }, ['1 unread mention']],
    [{ decisions: 0, mentions: 3 }, ['3 unread mentions']],
    [{ decisions: 2, mentions: 1 }, ['2 open decisions', '1 unread mention']],
  ])('labels the counts of %j, and only those above zero', (w, labels) => {
    expect(rows('', w)).toEqual(labels)
  })

  it('opens the Decisions segment for decisions and the Mentions segment for mentions', () => {
    const found = paletteResults(replica([]), '', null, null, 'me', waiting(1, 1)).waiting
    expect(found.map((row) => row.to)).toEqual([path.decisions(), path.inbox()])
  })

  it('keeps a row only while the query matches its label, whatever the case', () => {
    expect(rows('OPEN', waiting(2, 1))).toEqual(['2 open decisions'])
    expect(rows('mention', waiting(2, 3))).toEqual(['3 unread mentions'])
    expect(rows('zzz', waiting(2, 3))).toEqual([])
  })

  it('is the first section, above the commands, and absent when nothing waits', () => {
    const titles = (w: { decisions: number; mentions: number }) =>
      paletteSections(paletteResults(replica([]), '', null, null, 'me', w)).map((s) => s.title)
    expect(titles(waiting(1, 0))).toEqual(['Waiting for you', 'Commands'])
    expect(titles(waiting(0, 0))).toEqual(['Commands'])
  })

  it('leaves the other results alone when the query matches none of the rows', () => {
    const found = paletteResults(replica([]), 'members', null, null, 'me', waiting(2, 2))
    expect(found.waiting).toEqual([])
    expect(found.commands.map((c) => c.id)).toEqual(['members', 'members-roles'])
  })
})

describe('the row the palette selects', () => {
  it('is the first row until one is chosen, or when the chosen one is gone', () => {
    expect(selectedAt(['waiting-decisions', 'ZIR-1'], null)).toBe(0)
    expect(selectedAt(['waiting-decisions', 'ZIR-1'], 'ZIR-9')).toBe(0)
  })

  it('stays on the chosen row when rows arrive above it or leave', () => {
    expect(selectedAt(['decisions', 'ZIR-1', 'ZIR-2'], 'ZIR-1')).toBe(1)
    expect(selectedAt(['waiting-decisions', 'decisions', 'ZIR-1', 'ZIR-2'], 'ZIR-1')).toBe(2)
    expect(selectedAt(['decisions', 'ZIR-2'], 'ZIR-1')).toBe(0)
  })
})

/** The cases of the Views group, which the phone is held to as well. */
type ViewSearch = {
  reader: string
  projects: Project[]
  views: View[]
  cases: { name: string; query: string; current: string | null; found: string[] }[]
}
const viewSearch = JSON.parse(readFileSync(fileURLToPath(new URL('../../../android/parity/view-search.json', import.meta.url)), 'utf8')) as ViewSearch

describe('saved views in the palette', () => {
  const r: Replica = {
    ...EMPTY_REPLICA,
    projects: Object.fromEntries(viewSearch.projects.map((p) => [p.id, p])),
    views: Object.fromEntries(viewSearch.views.map((v) => [v.id, v])),
  }

  it.each(viewSearch.cases)('$name', ({ query, current, found }) => {
    expect(paletteResults(r, query, null, current, viewSearch.reader).views.map((v) => v.view.id)).toEqual(found)
  })

  it('groups them after Projects and before Issues', () => {
    const withIssue = { ...r, issues: { 'ZIR-1': { ...issue(1, 'Zirkular issue', 1), project_id: 'p_zir' } } }
    expect(paletteSections(paletteResults(withIssue, 'zirkular')).map((s) => s.title)).toEqual(['Projects', 'Views', 'Issues'])
  })
})

/** The cases of the word-start matching, which the phone is held to as well. */
type WordSearch = {
  projects: Project[]
  issues: Pick<Issue, 'key' | 'project_id' | 'title' | 'updated_at'>[]
  views: View[]
  members: Pick<Member, 'id' | 'name' | 'created_at'>[]
  waiting: { decisions: number; mentions: number }
  cases: { name: string; query: string; found: Partial<Record<'waiting' | 'commands' | 'projects' | 'views' | 'issues' | 'members', string[]>> }[]
}
const wordSearch = JSON.parse(readFileSync(fileURLToPath(new URL('../../../android/parity/word-search.json', import.meta.url)), 'utf8')) as WordSearch
const byId = <T extends { id: string }>(rows: T[]) => Object.fromEntries(rows.map((row) => [row.id, row]))

describe('word starts in the palette', () => {
  const r: Replica = {
    ...EMPTY_REPLICA,
    projects: byId(wordSearch.projects),
    views: byId(wordSearch.views),
    members: byId(wordSearch.members.map((m) => ({ ...member(m.id, m.name), created_at: m.created_at }))),
    issues: Object.fromEntries(wordSearch.issues.map((i) => [i.key, { ...issue(Number(i.key.split('-')[1]), i.title, i.updated_at), ...i }])),
  }
  const search = (query: string) => paletteResults(r, query, null, null, 'me', wordSearch.waiting)

  it.each(wordSearch.cases)('$name', ({ query, found }) => {
    const { waiting, commands, projects, views, issues, members } = search(query)
    expect({
      waiting: waiting.map((row) => row.label),
      commands: commands.map((c) => c.label),
      projects: projects.map((p) => p.id),
      views: views.map((v) => v.view.id),
      issues: issues.map((i) => i.key),
      members: members.map((m) => m.id),
    }).toEqual({ waiting: [], commands: [], projects: [], views: [], issues: [], members: [], ...found })
  })

  it('ranks a title that holds the term as typed, punctuation included, above what the letters alone match', () => {
    expect(search('c++').issues[0]!.key).toBe('CAF-1')
  })
})
