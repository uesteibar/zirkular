import { beforeEach, describe, expect, it, vi } from 'vitest'

const memory = new Map<string, string>()
vi.stubGlobal('localStorage', {
  getItem: (k: string) => memory.get(k) ?? null,
  setItem: (k: string, v: string) => void memory.set(k, v),
})

/** A fresh store, as after a page reload. */
const reload = async () => {
  vi.resetModules()
  return await import('./state')
}

const PROJECT = 'p-123'
const OTHER = 'p-456'

describe('the layout of each page', () => {
  beforeEach(() => memory.clear())

  it('starts as before: Board on projects and All projects, List on My issues', async () => {
    const { layoutOf, MY_PAGE, ALL_PAGE } = await reload()
    expect(layoutOf(PROJECT)).toBe('board')
    expect(layoutOf(ALL_PAGE)).toBe('board')
    expect(layoutOf(MY_PAGE)).toBe('list')
  })

  it('takes the old shared value for pages that have none of their own', async () => {
    memory.set('zk-layout', 'list')
    const { layoutOf, ALL_PAGE } = await reload()
    expect(layoutOf(PROJECT)).toBe('list')
    expect(layoutOf(ALL_PAGE)).toBe('list')
  })

  it('never gives My issues the Board, even from the old shared value', async () => {
    memory.set('zk-layout', 'board')
    const { layoutOf, MY_PAGE } = await reload()
    expect(layoutOf(MY_PAGE)).toBe('list')
  })

  it('opens My issues in Daily, asking for today each time it is asked', async () => {
    const { useUi, layoutOf, MY_PAGE } = await reload()
    useUi.getState().showDaily()
    useUi.getState().showDaily()
    expect(layoutOf(MY_PAGE)).toBe('daily')
    expect(useUi.getState().todayAsked).toBe(2)
  })

  it('is kept per page and survives a reload', async () => {
    const first = await reload()
    first.useUi.getState().setLayout(first.MY_PAGE, 'daily')
    first.useUi.getState().setLayout(PROJECT, 'list')
    const second = await reload()
    expect(second.layoutOf(second.MY_PAGE)).toBe('daily')
    expect(second.layoutOf(PROJECT)).toBe('list')
    expect(second.layoutOf(OTHER)).toBe('board')
    expect(memory.get('zk-layout')).toBeUndefined()
  })

  it('switches a project between Board and List with the toggle, and from Daily to Board', async () => {
    const { useUi, layoutOf } = await reload()
    useUi.getState().toggleLayout(PROJECT)
    expect(layoutOf(PROJECT)).toBe('list')
    useUi.getState().toggleLayout(PROJECT)
    expect(layoutOf(PROJECT)).toBe('board')
    useUi.getState().setLayout(PROJECT, 'daily')
    useUi.getState().toggleLayout(PROJECT)
    expect(layoutOf(PROJECT)).toBe('board')
  })

  it('ignores a stored value the page cannot show', async () => {
    memory.set('zk-layout:my', 'board')
    memory.set(`zk-layout:${PROJECT}`, 'mosaic')
    const { layoutOf, MY_PAGE } = await reload()
    expect(layoutOf(MY_PAGE)).toBe('list')
    expect(layoutOf(PROJECT)).toBe('board')
  })
})

describe('the Daily grouping of each page', () => {
  beforeEach(() => memory.clear())

  it('defaults to Project on My issues and All projects, Status on a project page', async () => {
    const { dailyGroupOf, MY_PAGE, ALL_PAGE } = await reload()
    expect(dailyGroupOf(MY_PAGE)).toBe('project')
    expect(dailyGroupOf(ALL_PAGE)).toBe('project')
    expect(dailyGroupOf(PROJECT)).toBe('status')
  })

  it('opens My issues in Daily, asking for today each time it is asked', async () => {
    const { useUi, layoutOf, MY_PAGE } = await reload()
    useUi.getState().showDaily()
    useUi.getState().showDaily()
    expect(layoutOf(MY_PAGE)).toBe('daily')
    expect(useUi.getState().todayAsked).toBe(2)
  })

  it('is kept per page and survives a reload', async () => {
    const first = await reload()
    first.useUi.getState().setDailyGroup(PROJECT, 'none')
    const second = await reload()
    expect(second.dailyGroupOf(PROJECT)).toBe('none')
    expect(second.dailyGroupOf(OTHER)).toBe('status')
  })

  it('never groups a project page by project: every issue there is in it', async () => {
    memory.set(`zk-daily-group:${PROJECT}`, 'project')
    const { dailyGroupOf, dailyGroupings, useUi, MY_PAGE, ALL_PAGE } = await reload()
    expect(dailyGroupOf(PROJECT)).toBe('status')
    useUi.getState().setDailyGroup(PROJECT, 'project')
    expect(dailyGroupOf(PROJECT)).toBe('status')
    expect(dailyGroupings(PROJECT)).toEqual(['status', 'none'])
    expect(dailyGroupings(MY_PAGE)).toEqual(['project', 'status', 'none'])
    expect(dailyGroupings(ALL_PAGE)).toEqual(['project', 'status', 'none'])
  })
})

describe('a new issue opened while Daily shows a day', () => {
  beforeEach(() => memory.clear())

  it('is due that day, and not once Daily is gone', async () => {
    const { useUi } = await reload()
    useUi.getState().setDailyDay('2026-12-24')
    useUi.getState().openNewIssue('todo')
    expect(useUi.getState().newIssue).toEqual({ status: 'todo', project: undefined, due: '2026-12-24' })
    useUi.getState().setDailyDay(null)
    useUi.getState().openNewIssue()
    expect(useUi.getState().newIssue?.due).toBeUndefined()
  })
})
