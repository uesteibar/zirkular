import { describe, expect, it } from 'vitest'
import { defaultAssignee, firstDay, recurrenceOf } from './newIssue'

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
