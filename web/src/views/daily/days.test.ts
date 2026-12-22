import { afterEach, describe, expect, it } from 'vitest'
import type { Issue, LogEvent, Status } from '../../replica/types'
import { dayIssues, dayTitle, glassLevel, groupDaily, monthOfWeek, nextMonday, openWork, shiftMonth, statusBeforeDone, weekOf } from './days'

const PROJECTS = ['p1']

const TODAY = '2026-12-21' // a Monday

let n = 0
const issue = (due: string | null, status: Status = 'todo', more: Partial<Issue> = {}): Issue => ({
  key: `ZK-${++n}`,
  project_id: 'p1',
  number: n,
  epic_id: null,
  title: 't',
  description: '',
  status,
  assignee_id: null,
  due_date: due,
  complexity: null,
  labels: [],
  pull_requests: [],
  rank: 'm',
  creator_id: 'u1',
  created_at: 0,
  updated_at: 0,
  paused_by: null,
  paused_at: null,
  claim: null,
  ...more,
})

const keys = (list: Issue[]) => list.map((i) => i.key)

describe('the issues a day shows', () => {
  const late = issue('2026-12-18')
  const lateDone = issue('2026-12-18', 'done')
  const today = issue(TODAY, 'in_progress')
  const todayDone = issue(TODAY, 'done')
  const todayCanceled = issue(TODAY, 'canceled')
  const tomorrow = issue('2026-12-22')
  const undated = issue(null)
  const all = [late, lateDone, today, todayDone, todayCanceled, tomorrow, undated]

  it('today lists its own open issues, the open overdue ones apart, and its done ones as completed', () => {
    const day = dayIssues(all, TODAY, TODAY, PROJECTS)
    expect(keys(day.overdue)).toEqual([late.key])
    expect(keys(day.open)).toEqual([today.key])
    expect(keys(day.done)).toEqual([todayDone.key])
  })

  it('another day lists only its own issues, with no overdue group', () => {
    expect(dayIssues(all, '2026-12-22', TODAY, PROJECTS)).toEqual({ overdue: [], open: [tomorrow], done: [] })
    expect(dayIssues(all, '2026-12-18', TODAY, PROJECTS)).toEqual({ overdue: [], open: [late], done: [lateDone] })
  })

  it('never lists a canceled issue or one with no due date', () => {
    const day = dayIssues(all, TODAY, TODAY, PROJECTS)
    const shown = [...day.overdue, ...day.open, ...day.done]
    expect(shown).not.toContain(todayCanceled)
    expect(shown).not.toContain(undated)
  })

  it('lists the overdue issues oldest first, then in their manual order', () => {
    const older = issue('2026-12-01', 'todo', { rank: 'z' })
    const sameDayFirst = issue('2026-12-10', 'todo', { rank: 'a' })
    const sameDaySecond = issue('2026-12-10', 'todo', { rank: 'b' })
    expect(keys(dayIssues([sameDaySecond, sameDayFirst, older], TODAY, TODAY, PROJECTS).overdue)).toEqual([
      older.key,
      sameDayFirst.key,
      sameDaySecond.key,
    ])
  })

})

describe("a day's open work, which fills its glass", () => {
  it('counts the open issues due each day', () => {
    const work = openWork([issue(TODAY), issue(TODAY, 'in_review'), issue('2026-12-22'), issue('2026-12-24', 'backlog')], TODAY)
    expect(work).toEqual(new Map([[TODAY, 2], ['2026-12-22', 1], ['2026-12-24', 1]]))
  })

  it('puts the open overdue issues on today, and leaves past days empty', () => {
    const work = openWork([issue('2026-12-18'), issue('2026-12-20'), issue(TODAY)], TODAY)
    expect(work).toEqual(new Map([[TODAY, 3]]))
  })

  it('never counts done or canceled issues, nor undated ones', () => {
    const work = openWork([issue(TODAY, 'done'), issue('2026-12-18', 'canceled'), issue('2026-12-22', 'done'), issue(null)], TODAY)
    expect(work.size).toBe(0)
  })

  it('a glass is full at ten open issues and stays full past that', () => {
    expect(glassLevel(0)).toBe(0)
    expect(glassLevel(3)).toBe(0.3)
    expect(glassLevel(10)).toBe(1)
    expect(glassLevel(14)).toBe(1)
  })
})

describe('grouping in Daily', () => {
  const a = issue(TODAY, 'todo', { project_id: 'b-proj', rank: 'b' })
  const b = issue(TODAY, 'in_review', { project_id: 'a-proj', rank: 'c' })
  const c = issue(TODAY, 'backlog', { project_id: 'b-proj', rank: 'a' })
  const list = [a, b, c]

  it('by project follows the given project order, each in manual order', () => {
    expect(groupDaily(list, 'project', ['b-proj', 'a-proj'])).toEqual([
      { id: 'b-proj', issues: [c, a] },
      { id: 'a-proj', issues: [b] },
    ])
  })

  it('by status follows the list order of open statuses and leaves out empty ones', () => {
    expect(groupDaily(list, 'status', [])).toEqual([
      { id: 'in_review', issues: [b] },
      { id: 'todo', issues: [a] },
      { id: 'backlog', issues: [c] },
    ])
  })

  it('with none is one group in manual order', () => {
    expect(groupDaily(list, 'none', [])).toEqual([{ id: 'all', issues: [c, a, b] }])
  })

  it('puts the issues of a project missing from the order last', () => {
    const stray = issue(TODAY, 'todo', { project_id: 'gone' })
    expect(groupDaily([stray, a], 'project', ['b-proj']).map((g) => g.id)).toEqual(['b-proj', 'gone'])
  })
})

describe('issues with a due time', () => {
  const home = process.env.TZ
  afterEach(() => {
    if (home === undefined) delete process.env.TZ
    else process.env.TZ = home
  })
  /** Set in Madrid: `utc` is the moment, the stored day is the one in Madrid. */
  const timed = (due_date: string, utc: string, more: Partial<Issue> = {}) => issue(due_date, 'todo', { due_at: Date.parse(utc), ...more })

  it.each(['Europe/Madrid', 'America/New_York'])('come first in their day, by moment, then the ones without a time in %s', (zone) => {
    process.env.TZ = zone
    const plain = issue(TODAY, 'todo', { rank: 'a' })
    const late = timed(TODAY, `${TODAY}T19:00:00Z`, { rank: 'b' })
    const early = timed(TODAY, `${TODAY}T14:00:00Z`, { rank: 'z' })
    const sameTime = timed(TODAY, `${TODAY}T14:00:00Z`, { rank: 'c' })
    expect(keys(dayIssues([plain, late, early, sameTime], TODAY, TODAY, PROJECTS).open)).toEqual(keys([sameTime, early, late, plain]))
  })

  it('stand on the day of the reader, not on the day of the zone they were set in', () => {
    const lateNight = timed(TODAY, '2026-12-21T01:30:00Z') // 02:30 in Madrid, still Dec 20 at 20:30 in New York
    process.env.TZ = 'Europe/Madrid'
    expect(keys(dayIssues([lateNight], TODAY, TODAY, PROJECTS).open)).toEqual([lateNight.key])
    process.env.TZ = 'America/New_York'
    expect(keys(dayIssues([lateNight], '2026-12-20', '2026-12-20', PROJECTS).open)).toEqual([lateNight.key])
    expect(keys(dayIssues([lateNight], TODAY, '2026-12-20', PROJECTS).open)).toEqual([])
    expect(openWork([lateNight], '2026-12-20')).toEqual(new Map([['2026-12-20', 1]]))
  })

  it('whose time passed today stay in the list of today; only an earlier day is overdue there', () => {
    process.env.TZ = 'Europe/Madrid'
    const passed = timed(TODAY, `${TODAY}T00:15:00Z`)
    const yesterday = timed('2026-12-20', '2026-12-20T14:00:00Z')
    const day = dayIssues([passed, yesterday], TODAY, TODAY, PROJECTS)
    expect(keys(day.open)).toEqual([passed.key])
    expect(keys(day.overdue)).toEqual([yesterday.key])
  })
})

describe('the order of rows that share a rank', () => {
  const FIRST_PROJECT = 'first-proj'
  const SECOND_PROJECT = 'second-proj'
  const projectOrder = [FIRST_PROJECT, SECOND_PROJECT]
  const OVERDUE_DAY = '2026-12-18'
  const second = issue(TODAY, 'todo', { key: 'SB-1', project_id: SECOND_PROJECT, rank: 'm' })
  const first = issue(TODAY, 'todo', { key: 'FI-7', project_id: FIRST_PROJECT, rank: 'm' })
  const inputOrders = [
    [second, first],
    [first, second],
  ]

  it('rows of two projects with one rank follow the project order, whatever the input order', () => {
    for (const input of inputOrders) {
      expect(keys(groupDaily(input, 'none', projectOrder)[0].issues)).toEqual([first.key, second.key])
    }
  })

  it('overdue rows of two projects with one rank and one due date follow the project order', () => {
    const overdueSecond = issue(OVERDUE_DAY, 'todo', { key: 'SB-1', project_id: SECOND_PROJECT, rank: 'm' })
    const overdueFirst = issue(OVERDUE_DAY, 'todo', { key: 'FI-7', project_id: FIRST_PROJECT, rank: 'm' })
    for (const input of [[overdueSecond, overdueFirst], [overdueFirst, overdueSecond]]) {
      expect(keys(dayIssues(input, TODAY, TODAY, projectOrder).overdue)).toEqual([overdueFirst.key, overdueSecond.key])
    }
  })

  it('rows of one project with one rank in two statuses follow the key number, not its text', () => {
    const ten = issue(TODAY, 'in_review', { key: 'ZK-10', rank: 'm' })
    const two = issue(TODAY, 'todo', { key: 'ZK-2', rank: 'm' })
    for (const input of [[ten, two], [two, ten]]) {
      expect(keys(groupDaily(input, 'none', ['p1'])[0].issues)).toEqual(['ZK-2', 'ZK-10'])
    }
  })
})

describe('the week strip and the month', () => {
  it('a week starts on Monday', () => {
    expect(weekOf('2026-12-24')).toEqual(['2026-12-21', '2026-12-22', '2026-12-23', '2026-12-24', '2026-12-25', '2026-12-26', '2026-12-27'])
    expect(weekOf('2026-12-20')[0]).toBe('2026-12-14')
  })

  it('a week belongs to the month of its Thursday, which the open month shows in full weeks', () => {
    // Mon 28 Dec 2026 – Sun 3 Jan 2027: Thursday is 31 Dec.
    expect(monthOfWeek('2026-12-28')).toEqual({ year: 2026, month: 11, start: '2026-11-30', rows: 5, row: 4 })
    // Mon 29 Dec 2025 – Sun 4 Jan 2026: Thursday is 1 Jan.
    expect(monthOfWeek('2025-12-29')).toMatchObject({ year: 2026, month: 0, start: '2025-12-29', row: 0 })
    // February 2027 starts on a Monday and has exactly four weeks.
    expect(monthOfWeek('2027-02-01')).toMatchObject({ start: '2027-02-01', rows: 4 })
    // August 2026 spans six rows...
    expect(monthOfWeek('2026-08-24')).toMatchObject({ month: 7, rows: 6, row: 4 })
    // ...and its last row, the week of Mon 31 Aug, belongs to September.
    expect(monthOfWeek('2026-08-31')).toMatchObject({ month: 8, row: 0 })
  })

  it('the month arrows go to a week of the next or previous month', () => {
    expect(monthOfWeek(shiftMonth('2026-12-28', 1))).toMatchObject({ year: 2027, month: 0 })
    expect(monthOfWeek(shiftMonth('2026-12-28', -1))).toMatchObject({ year: 2026, month: 10 })
    expect(monthOfWeek(shiftMonth('2025-12-29', -1))).toMatchObject({ year: 2025, month: 11 })
  })
})

describe('day names', () => {
  it('names the days around today and dates the rest', () => {
    expect(dayTitle(TODAY, TODAY)).toBe('Today')
    expect(dayTitle('2026-12-22', TODAY)).toBe('Tomorrow')
    expect(dayTitle('2026-12-20', TODAY)).toBe('Yesterday')
    expect(dayTitle('2026-12-23', TODAY)).toBe('Wed 23 Dec')
    expect(dayTitle('2027-01-06', TODAY)).toBe('Wed 6 Jan 2027')
  })

  it('next Monday is the Monday of the coming week, a full week ahead on a Monday', () => {
    expect(nextMonday(TODAY)).toBe('2026-12-28')
    expect(nextMonday('2026-12-27')).toBe('2026-12-28')
    expect(nextMonday('2026-12-24')).toBe('2026-12-28')
  })
})

describe('the status a done issue goes back to', () => {
  const moved = (from: Status, to: Status): LogEvent => ({
    seq: 1,
    at: 0,
    actor: 'u1',
    kind: 'issue.updated',
    issue_key: 'ZK-1',
    payload: { key: 'ZK-1', status: { from, to } },
  })

  it('is the status it had before it was last marked done', () => {
    expect(statusBeforeDone([moved('todo', 'in_progress'), moved('in_progress', 'done')])).toBe('in_progress')
    expect(statusBeforeDone([moved('in_review', 'done'), moved('done', 'todo'), moved('waiting', 'done')])).toBe('waiting')
  })

  it('is Todo when the history does not say', () => {
    expect(statusBeforeDone(undefined)).toBe('todo')
    expect(statusBeforeDone([])).toBe('todo')
    expect(statusBeforeDone([moved('canceled', 'done')])).toBe('todo')
  })
})
