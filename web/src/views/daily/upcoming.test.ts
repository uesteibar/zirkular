import { describe, expect, it } from 'vitest'
import type { Occurrence } from '../../api'
import type { Issue, Recurrence } from '../../replica/types'
import type { ViewFilter } from '../../replica/types'
import { letsThrough } from '../filters'
import { dayIssues, groupDaily, openWork } from './days'
import { isUpcoming, upcomingIssues, upcomingNote, upcomingTip } from './upcoming'

const TODAY = '2026-12-21'
const TOMORROW = '2026-12-22'
const ME = 'm_me'
const ANA = 'm_ana'
const NINE_TOMORROW = Date.parse('2026-12-22T09:00:00Z')
const FIVE_TOMORROW = Date.parse('2026-12-22T17:00:00Z')

const recurrence = (id: string, more: Partial<Recurrence> = {}, template: Partial<Recurrence['template']> = {}): Recurrence => ({
  id,
  project_id: 'p1',
  text: 'every weekday at 9',
  rule: 'FREQ=WEEKLY',
  rule_kind: 'rrule',
  sentence: 'Every weekday at 09:00',
  tz: 'UTC',
  starts_at: 0,
  template: { title: id + ' title', description: '', labels: [], assignee_id: ME, epic_id: null, complexity: null, ...template },
  paused: false,
  maker_id: ME,
  created_at: 0,
  updated_at: 0,
  ...more,
})

const occurrence = (recurrence_id: string, at: number, more: Partial<Occurrence> = {}): Occurrence => ({
  recurrence_id,
  project_id: 'p1',
  at,
  day: new Date(at).toISOString().slice(0, 10),
  title: 'as the server read it',
  assignee_id: ME,
  queued: false,
  ...more,
})

const realIssue = (key: string, due: string, more: Partial<Issue> = {}): Issue => ({
  key,
  project_id: 'p1',
  number: Number(key.split('-')[1]),
  epic_id: null,
  title: key,
  description: '',
  status: 'todo',
  assignee_id: ME,
  due_date: due,
  complexity: null,
  labels: [],
  pull_requests: [],
  rank: 'm',
  creator_id: ME,
  created_at: 0,
  updated_at: 0,
  paused_by: null,
  paused_at: null,
  claim: null,
  ...more,
})

const byId = <T extends { id: string }>(...xs: T[]) => Object.fromEntries(xs.map((x) => [x.id, x]))
const byKey = (...xs: Issue[]) => Object.fromEntries(xs.map((x) => [x.key, x]))

describe('the upcoming copies Daily shows', () => {
  const report = recurrence('rec_report', {}, { title: 'Daily report', labels: ['ops'], epic_id: 'e1', complexity: 'mid' })

  it('shows a future period as the issue it will become: the current template, due on its day, in Todo', () => {
    const [row] = upcomingIssues([occurrence(report.id, NINE_TOMORROW)], { recurrences: byId(report), issues: {} })
    expect(isUpcoming(row!)).toBe(true)
    expect(row).toMatchObject({
      title: 'Daily report',
      project_id: 'p1',
      due_date: TOMORROW,
      status: 'todo',
      assignee_id: ME,
      labels: ['ops'],
      epic_id: 'e1',
      complexity: 'mid',
      recurrence_id: report.id,
      occurrence_at: NINE_TOMORROW,
    })
    expect(isUpcoming(realIssue('ZK-1', TOMORROW))).toBe(false)
  })

  it('never shows a queued period: the open copy stands for it', () => {
    const queued = occurrence(report.id, Date.parse('2026-12-18T09:00:00Z'), { queued: true })
    expect(upcomingIssues([queued], { recurrences: byId(report), issues: {} })).toEqual([])
  })

  it('drops a period once its copy exists, so a fresh copy never shows twice', () => {
    const copy = realIssue('ZK-9', TOMORROW, { recurrence_id: report.id, occurrence_at: NINE_TOMORROW })
    const rows = upcomingIssues([occurrence(report.id, NINE_TOMORROW), occurrence(report.id, FIVE_TOMORROW)], {
      recurrences: byId(report),
      issues: byKey(copy),
    })
    expect(rows.map((r) => r.occurrence_at)).toEqual([FIVE_TOMORROW])
  })

  it('drops the periods of a recurrence paused or deleted here before the server answers again', () => {
    const paused = recurrence('rec_paused', { paused: true })
    const rows = upcomingIssues([occurrence(paused.id, NINE_TOMORROW), occurrence('rec_deleted', NINE_TOMORROW)], {
      recurrences: byId(paused),
      issues: {},
    })
    expect(rows).toEqual([])
  })

  it("narrows by the page's filters on the template's fields", () => {
    const anas = recurrence('rec_ana', {}, { assignee_id: ANA })
    const rows = upcomingIssues([occurrence(report.id, NINE_TOMORROW), occurrence(anas.id, NINE_TOMORROW)], {
      recurrences: byId(report, anas),
      issues: {},
    })
    const held = (filter: ViewFilter) => rows.filter(letsThrough({ filters: [filter], sub_issues: true }, [], { me: ANA, now: 0 })).map((r) => r.recurrence_id)
    expect(held({ field: 'assignee', op: 'is', values: ['me'] })).toEqual([anas.id])
    expect(held({ field: 'label', op: 'is', values: ['ops'] })).toEqual([report.id])
  })
})

describe('upcoming copies among the issues of a day', () => {
  const report = recurrence('rec_report')
  const standup = recurrence('rec_standup')
  const view = { recurrences: byId(report, standup), issues: {} }
  // The server lists periods by time; Daily must not depend on it.
  const upcoming = upcomingIssues([occurrence(report.id, FIVE_TOMORROW), occurrence(standup.id, NINE_TOMORROW)], view)
  const real = realIssue('ZK-3', TOMORROW, { rank: 'a' })

  it('lists them first in their project, where the server puts a new copy, and earlier periods first', () => {
    const day = dayIssues([real, ...upcoming], TOMORROW, TODAY, ['p1'])
    expect(day.open.map((i) => i.recurrence_id ?? i.key)).toEqual([standup.id, report.id, real.key])
    expect(groupDaily(day.open, 'project', ['p1'])[0]!.issues.map((i) => i.recurrence_id ?? i.key)).toEqual([standup.id, report.id, real.key])
  })

  it("counts them in their day's glass", () => {
    expect(openWork([real, ...upcoming], TODAY).get(TOMORROW)).toBe(3)
  })
})

describe('a recurrence with several periods on one day', () => {
  const sweep = recurrence('rec_sweep', { text: 'every 15 minutes', sentence: 'Every 15 minutes' })
  const at = (time: string, day = TOMORROW) => Date.parse(`${day}T${time}:00Z`)
  const DAY_AFTER = '2026-12-23'
  // Out of order on purpose: the fold must not depend on the order the server lists periods in.
  const periods = [occurrence(sweep.id, at('09:15')), occurrence(sweep.id, at('23:45')), occurrence(sweep.id, at('09:00')), occurrence(sweep.id, at('09:00', DAY_AFTER))]
  const [many, one] = upcomingIssues(periods, { recurrences: byId(sweep), issues: {} })

  it("shows one row a day: the day's first period, standing for all of them", () => {
    expect([many, one].map((r) => [r!.due_date, r!.occurrence_at, r!.periods])).toEqual([
      [TOMORROW, at('09:00'), 3],
      [DAY_AFTER, at('09:00', DAY_AFTER), 1],
    ])
  })

  it("counts once in its day's glass", () => {
    expect(openWork([many!, one!], TODAY).get(TOMORROW)).toBe(1)
  })

  it('counts only the periods still to come once one has its copy', () => {
    const copy = realIssue('ZK-9', TOMORROW, { recurrence_id: sweep.id, occurrence_at: at('09:00') })
    const [first] = upcomingIssues(periods, { recurrences: byId(sweep), issues: byKey(copy) })
    expect([first!.occurrence_at, first!.periods]).toEqual([at('09:15'), 2])
  })

  it('says in its meta how many periods the day has, and nothing for a single one', () => {
    expect(upcomingNote(many!, sweep.sentence, TOMORROW)).toBe('every 15 minutes · 3 today')
    expect(upcomingNote(many!, sweep.sentence, TODAY)).toBe('every 15 minutes · 3 that day')
    expect(upcomingNote(one!, sweep.sentence, TODAY)).toBeNull()
  })

  it("names the day's first and last time in its tooltip, or when a single copy is made", () => {
    expect(upcomingTip(many!, 'UTC', TODAY)).toBe('Repeats · 09:00 to 23:45')
    expect(upcomingTip(one!, 'UTC', TODAY)).toBe('Repeats · created Wed 23 Dec at 09:00')
  })
})
