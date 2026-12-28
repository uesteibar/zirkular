import { describe, expect, it } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { EMPTY_REPLICA, type LogEvent, type ViewFilter } from '../replica/types'
import { defaultAssignee, firstDay, freshPicks, keptPicks, recurrenceOf, startOf, type Asked } from './newIssue'

describe('the assignee a new issue starts with', () => {
  it('is me on My issues and unassigned elsewhere', () => {
    expect(defaultAssignee('/home/my', 'u1')).toBe('u1')
    expect(defaultAssignee('/home/project/p1', 'u1')).toBeNull()
    expect(defaultAssignee('/home/my', null)).toBeNull()
  })
})

describe('a new issue set to repeat', () => {
  const preview = { rule: 'FREQ=DAILY;BYHOUR=9', rule_kind: 'rrule' as const, sentence: 'Every day at 09:00', tz: 'America/New_York', next: [Date.UTC(2026, 11, 22, 14), Date.UTC(2026, 11, 23, 14)] }
  const fields = { title: 'Water the plants', description: 'The big ones too', assignee: 'u1', epic: 'e1', complexity: 'mid' as const, labels: ['home'] }

  it('becomes a recurrence whose template is what the dialog holds', () => {
    expect(recurrenceOf({ text: 'every day at 9', tz: 'America/New_York', preview }, fields)).toEqual({
      text: 'every day at 9',
      tz: 'America/New_York',
      title: 'Water the plants',
      description: 'The big ones too',
      assignee_id: 'u1',
      epic_id: 'e1',
      complexity: 'mid',
      labels: ['home'],
    })
  })

  it('leaves the zone to the server when none was picked, and leaves out what is empty', () => {
    const body = recurrenceOf({ text: 'every day at 9', tz: null, preview }, { ...fields, assignee: null, epic: null, complexity: null, labels: [] })
    expect(body).toEqual({ text: 'every day at 9', title: 'Water the plants', description: 'The big ones too' })
  })

  it('is due, first, on the day of its first period in its own zone', () => {
    expect(firstDay(preview)).toBe('2026-12-22')
    expect(firstDay({ ...preview, tz: 'Pacific/Kiritimati', next: [Date.UTC(2026, 11, 22, 11)] })).toBe('2026-12-23')
    expect(firstDay({ ...preview, next: [] })).toBeNull()
  })
})

const events: [kind: string, payload: object][] = [
  ['member.joined', { id: 'u1', kind: 'human', name: 'Ane', short: 'Ane', avatar: 'orbit', email: null, role: null }],
  ['member.joined', { id: 'a1', kind: 'agent', name: 'Scout', short: 'Scout', avatar: 'orbit', email: null, role: null }],
  ['member.joined', { id: 'a2', kind: 'agent', name: 'Forge', short: 'Forge', avatar: 'orbit', email: null, role: null }],
  ['project.created', { id: 'p1', key: 'OPS', name: 'Ops' }],
  ['project.agent_access', { id: 'p1', access: 'selected', agents: ['a1'] }],
  ['epic.created', { id: 'live', project_id: 'p1', name: 'Search', description: '' }],
  ['epic.created', { id: 'old', project_id: 'p1', name: 'Launch', description: '' }],
  ['epic.updated', { id: 'old', archived: true }],
  ['label.created', { name: 'Bug' }],
]
const r = applyEvents(
  EMPTY_REPLICA,
  events.map(([kind, payload], n): LogEvent => ({ seq: n + 1, at: n + 1, actor: 'u1', kind, issue_key: null, payload })),
)
const page = { projectId: 'p1', me: 'u1', today: '2026-12-28' }
const is = (field: ViewFilter['field'], ...values: string[]): ViewFilter => ({ field, op: 'is', values })
const start = (...filters: ViewFilter[]) => startOf(r, { ...page, filters })

describe('what the filters of its page give a new issue', () => {
  it.each<[ViewFilter, object]>([
    [is('status', 'in_review'), { status: 'in_review' }],
    [is('assignee', 'me'), { assignee: 'u1' }],
    [is('assignee', 'a1'), { assignee: 'a1' }],
    [is('epic', 'live'), { epic: 'live' }],
    [is('label', 'bug'), { labels: ['Bug'] }],
    [is('due', 'today'), { day: '2026-12-28' }],
    [is('complexity', 'deep'), { complexity: 'deep' }],
  ])('is the one value of %o', (filter, given) => expect(start(filter)).toEqual(given))

  it.each<[string, ViewFilter]>([
    ['a closed status', is('status', 'done')],
    ['a canceled one', is('status', 'canceled')],
    ['what it is not', { ...is('label', 'bug'), op: 'is_not' }],
    ['several values', is('assignee', 'me', 'a1')],
    ['no assignee', is('assignee', 'none')],
    ['someone who left', is('assignee', 'gone')],
    ['someone the project is closed to', is('assignee', 'a2')],
    ['an archived epic', is('epic', 'old')],
    ['a deleted epic', is('epic', 'gone')],
    ['a deleted label', is('label', 'chore')],
    ['overdue', is('due', 'overdue')],
    ['the next days', is('due', 'next_7_days')],
    ['no complexity', is('complexity', 'none')],
  ])('is nothing from %s', (_, filter) => expect(start(filter)).toEqual({}))
})

describe('the picks a new issue opens with', () => {
  const given = start(is('status', 'in_review'), is('epic', 'live'), is('assignee', 'a1'), is('due', 'today'))
  const fresh = (asked: Asked = {}) => freshPicks({ project: 'p1', assignee: null, asked, start: given })

  it('come from the filters, unless the button that opened it asks for something else', () => {
    expect(fresh()).toMatchObject({ project: 'p1', status: 'in_review', epic: 'live', assignee: 'a1', dueChoice: { own: { day: '2026-12-28', time: null } } })
    expect(fresh({ status: 'backlog', day: '2027-01-02', lane: { epic_id: null } })).toMatchObject({ status: 'backlog', epic: null, assignee: 'a1', dueChoice: { own: { day: '2027-01-02' } } })
    expect(fresh({ lane: { assignee_id: 'u1' } })).toMatchObject({ assignee: 'u1', epic: 'live' })
  })

  it('are those of a kept draft, under what the button asks for', () => {
    const saved = { project: 'p1', epic: null, status: 'todo' as const, assignee: 'u1', complexity: null, labels: ['Bug'], due: null, repeat: null }
    const kept = (asked: Asked) => keptPicks(saved, fresh(asked), asked, r)
    expect(kept({})).toMatchObject({ status: 'todo', epic: null, assignee: 'u1', labels: ['Bug'] })
    expect(kept({ lane: { epic_id: 'live' }, status: 'backlog' })).toMatchObject({ status: 'backlog', epic: 'live', assignee: 'u1' })
  })
})
