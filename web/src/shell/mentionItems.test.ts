import { describe, expect, it } from 'vitest'
import { EMPTY_REPLICA, type Issue, type Member, type Project, type Replica } from '../replica/types'
import { filterItems, type MenuConfig } from '../ui/menu'
import { ISSUE_ID_PREFIX, MENTION_MAX_ITEMS, mentionItems } from './issueMenus'

const member = (id: string, name: string, short: string): Member => ({
  id,
  kind: 'human',
  name,
  short,
  avatar: 'X',
  email: null,
  role: 'Member',
  created_at: 0,
  revoked_at: null,
})
const replica = (members: Member[], projects: Project[] = [], issues: Issue[] = []): Replica => ({
  ...EMPTY_REPLICA,
  members: Object.fromEntries(members.map((m) => [m.id, m])),
  projects: Object.fromEntries(projects.map((p) => [p.id, p])),
  issues: Object.fromEntries(issues.map((i) => [i.key, i])),
})

const project = (id: string, key: string, name: string, created_at = 1): Project => ({ id, key, name, next_number: 1, created_at })

const issue = (key: string, updated_at: number): Issue => ({
  key,
  project_id: 'p_1',
  number: Number(key.split('-')[1]),
  epic_id: null,
  title: `Issue ${key}`,
  description: '',
  status: 'todo',
  assignee_id: null,
  due_date: null,
  complexity: null,
  labels: [],
  pull_requests: [],
  rank: 'V',
  creator_id: 'a',
  created_at: updated_at,
  updated_at,
  paused_by: null,
  paused_at: null,
  claim: null,
})

describe('mentionItems', () => {
  it('shows the short name of each person', () => {
    const labels = mentionItems(replica([member('a', 'Ane Goikoetxea', 'Ane'), member('u', 'Unai Esteibar', 'Unai')])).map((i) => i.label)
    expect(labels.sort()).toEqual(['Ane', 'Unai'])
  })

  it('shows full names when two people share a short name', () => {
    const labels = mentionItems(replica([member('a', 'Unai Esteibar', 'Unai'), member('b', 'Unai Garcia', 'Unai'), member('c', 'Ane Goikoetxea', 'Ane')])).map((i) => i.label)
    expect(labels.sort()).toEqual(['Ane', 'Unai Esteibar', 'Unai Garcia'])
  })

  it('lists people, then projects with their key as hint and searchable, then issues', () => {
    const items = mentionItems(replica([member('m_1', 'Ane', 'Ane')], [project('p_1', 'ZIR', 'Tracker')], [issue('ZIR-1', 5)]))
    expect(items.map((i) => [i.group, i.id])).toEqual([
      ['People', 'm_1'],
      ['Projects', 'p_1'],
      ['Issues', ISSUE_ID_PREFIX + 'ZIR-1'],
    ])
    const projectRow = items.find((i) => i.id === 'p_1')!
    expect(projectRow).toMatchObject({ label: 'Tracker', hint: 'ZIR', search: 'ZIR' })

    const cfg: MenuConfig = { sig: 'mention', kind: 'mention', title: 'Mention', items, maxItems: MENTION_MAX_ITEMS, selected: () => [], onPick: () => {} }
    expect(filterItems(cfg, 'zir').map((i) => i.id)).toEqual(['p_1', ISSUE_ID_PREFIX + 'ZIR-1'])
  })

  it('keeps people and projects under the cap when there are many issues', () => {
    const issues = Array.from({ length: 30 }, (_, k) => issue(`ZIR-${k + 1}`, k))
    const items = mentionItems(replica([member('m_1', 'Ane', 'Ane')], [project('p_1', 'ZIR', 'Zirkular')], issues))
    const cfg: MenuConfig = { sig: 'mention', kind: 'mention', title: 'Mention', items, maxItems: MENTION_MAX_ITEMS, selected: () => [], onPick: () => {} }
    const shown = filterItems(cfg, '')
    expect(shown).toHaveLength(MENTION_MAX_ITEMS)
    expect(shown.map((i) => i.id)).toEqual(expect.arrayContaining(['m_1', 'p_1']))
  })
})
