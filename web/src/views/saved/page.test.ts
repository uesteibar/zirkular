// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../../api'
import { applyEvents } from '../../replica/reducer'
import { receiveEvents, useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type LogEvent, type View, type ViewFilter } from '../../replica/types'
import { useSession } from '../../session'
import { useUi } from '../../ui/state'
import { resetToasts } from '../../ui/toast'
import { lastToast } from '../../ui/toast.testkit'
import { cancelForm, changeDisplay, displayOf, filtersOf, isChanged, openEditForm, openNewForm, rememberPage, resetView, saveView, setFilters, setFormName, submitForm, toggleLayout, useViews, wayBack } from './page'

const PROJECT = 'p1'
const display: View['display'] = { layout: 'list', group: 'none', daily_group: 'status', done: false, canceled: false, sub_issues: true }
const bugs: ViewFilter = { field: 'label', op: 'is', values: ['bug'] }
const mine: ViewFilter = { field: 'assignee', op: 'is', values: ['me'] }
const today: ViewFilter = { field: 'due', op: 'is', values: ['today'] }
const view = (id: string, more: Partial<View> = {}): View => ({ id, project_id: PROJECT, name: id, filters: [bugs], display, rank: 'V', maker_id: 'u1', created_at: 1, ...more })

const V1 = { projectId: PROJECT, viewId: 'v1' }
const V2 = { projectId: PROJECT, viewId: 'v2' }
const ALL = { projectId: PROJECT, viewId: null }

let seq = 0
const event = (kind: string, payload: object): LogEvent => ({ seq: ++seq, at: seq, actor: 'u2', kind, issue_key: null, payload })
/** What someone else saved arrives. */
const saved = (change: Record<string, { from: unknown; to: unknown }>) => receiveEvents([event('view.updated', { id: 'v1', ...change })])

beforeEach(() => {
  seq = 0
  localStorage.clear()
  useSession.setState({ member: { id: 'u1' } as Member })
  useUi.setState({ layouts: {}, dailyGroups: {}, doneOpen: {}, canceledOpen: {}, groupBy: 'none', showSubIssues: true })
  useViews.setState(useViews.getInitialState())
  resetToasts()
  const base = applyEvents(EMPTY_REPLICA, [event('project.created', { id: PROJECT, key: 'OPS', name: 'Ops' }), event('view.created', view('v1')), event('view.created', view('v2', { rank: 'k' }))])
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
})
afterEach(() => vi.restoreAllMocks())

describe('a change to a view', () => {
  it('shows what differs over what is saved, on that view only', () => {
    expect(isChanged('v1')).toBe(false)
    setFilters(V1, [bugs, mine])
    changeDisplay(V1, { layout: 'board' })
    expect(isChanged('v1')).toBe(true)
    expect(filtersOf(V1)).toEqual([bugs, mine])
    expect(displayOf(V1)).toEqual({ ...display, layout: 'board' })
    expect(isChanged('v2')).toBe(false)
    expect(filtersOf(V2)).toEqual([bugs])
  })

  it('is gone once everything is set back by hand', () => {
    changeDisplay(V1, { done: true })
    setFilters(V1, [bugs, mine])
    setFilters(V1, [bugs])
    expect(isChanged('v1')).toBe(true)
    changeDisplay(V1, { done: false })
    expect(isChanged('v1')).toBe(false)
  })

  it('leaves what it did not touch to the server', () => {
    changeDisplay(V1, { done: true })
    saved({ filters: { from: [bugs], to: [today] }, display: { from: display, to: { ...display, layout: 'board' } } })
    expect(filtersOf(V1)).toEqual([today])
    expect(displayOf(V1)).toEqual({ ...display, layout: 'board', done: true })
  })

  it('is gone for good when the server comes to say the same', () => {
    changeDisplay(V1, { group: 'epic' })
    saved({ display: { from: display, to: { ...display, group: 'epic' } } })
    expect(isChanged('v1')).toBe(false)
    saved({ display: { from: { ...display, group: 'epic' }, to: display } })
    expect(displayOf(V1).group).toBe('none')
  })

  it('goes with Reset', () => {
    setFilters(V1, [])
    changeDisplay(V1, { layout: 'daily' })
    resetView('v1')
    expect(filtersOf(V1)).toEqual([bugs])
    expect(displayOf(V1)).toEqual(display)
  })

  it('never touches the settings of this device, nor they it', () => {
    changeDisplay(V1, { layout: 'board', group: 'epic', done: true, sub_issues: false })
    expect(displayOf(ALL)).toMatchObject({ group: 'none', done: false, sub_issues: true })
    const before = displayOf(V2)
    changeDisplay(ALL, { layout: 'daily', group: 'assignee', canceled: true })
    expect(displayOf(ALL)).toMatchObject({ layout: 'daily', group: 'assignee', canceled: true })
    expect(displayOf(V2)).toEqual(before)
    expect(isChanged('v2')).toBe(false)
  })
})

describe('the layout toggle', () => {
  it.each([['All issues', ALL], ['a view', V1]])('swaps Board and List on %s, and goes from Daily to Board', (_, page) => {
    changeDisplay(page, { layout: 'list' })
    const seen = [1, 2, 3].map(() => (toggleLayout(page), displayOf(page).layout))
    changeDisplay(page, { layout: 'daily' })
    toggleLayout(page)
    expect([...seen, displayOf(page).layout]).toEqual(['board', 'list', 'board', 'board'])
  })
})

describe('the way back to a project', () => {
  it('is the view it showed last, while it is there', () => {
    expect(wayBack(PROJECT)).toBe('/project/p1')
    rememberPage(V1)
    expect(wayBack(PROJECT)).toBe('/project/p1/view/v1')
    receiveEvents([event('view.deleted', view('v1'))])
    expect(wayBack(PROJECT)).toBe('/project/p1')
  })
})

describe('Save', () => {
  it('sends only what changed, and says so to everyone', async () => {
    const send = vi.spyOn(api, 'updateView').mockResolvedValue({ events: [] })
    changeDisplay(V1, { layout: 'board' })
    const sent = saveView('v1')
    expect(isChanged('v1')).toBe(false)
    expect(displayOf(V1).layout).toBe('board')
    await sent
    expect(send).toHaveBeenCalledWith('v1', { display: { layout: 'board' } })
    expect(lastToast()).toMatchObject({ message: 'View saved for everyone in Ops', icon: 'check' })
  })

  it('puts the change back when it is refused, under one made meanwhile', async () => {
    let refuse!: (e: unknown) => void
    vi.spyOn(api, 'updateView').mockReturnValue(new Promise((_, no) => (refuse = no)))
    setFilters(V1, [mine])
    changeDisplay(V1, { layout: 'board' })
    const sent = saveView('v1')
    changeDisplay(V1, { layout: 'daily' })
    refuse(new ApiError(400, 'invalid', 'Too many values'))
    await sent
    expect(filtersOf(V1)).toEqual([mine])
    expect(displayOf(V1).layout).toBe('daily')
    expect(isChanged('v1')).toBe(true)
    expect(lastToast()).toMatchObject({ message: 'Too many values', icon: 'x' })
  })
})

describe('the form', () => {
  it('starts a new view with what is on screen, and Cancel puts everything back', () => {
    setFilters(V1, [mine])
    openNewForm(V1)
    setFilters(V1, [mine, today])
    changeDisplay(V1, { layout: 'board' })
    expect(filtersOf(V1)).toEqual([mine, today])
    cancelForm()
    expect(filtersOf(V1)).toEqual([mine])
    expect(displayOf(V1)).toEqual(display)
  })

  it('makes the view last in its project, opens it, and takes the filters from All issues', async () => {
    const made = view('v3', { name: 'Late', filters: [today], rank: 'z' })
    const send = vi.spyOn(api, 'createView').mockResolvedValue({ view: made, events: [event('view.created', made)] })
    setFilters(ALL, [today])
    changeDisplay(ALL, { layout: 'board' })
    openNewForm(ALL)
    setFormName('  Late ')
    expect(await submitForm()).toBe('v3')
    expect(send).toHaveBeenCalledWith(PROJECT, { name: 'Late', filters: [today], display: { ...display, layout: 'board' } }, expect.any(String))
    expect(useViews.getState().form).toBeNull()
    expect(filtersOf(ALL)).toEqual([])
    expect(lastToast()).toMatchObject({ message: 'View saved for everyone in Ops' })
  })

  it('stays open with what it holds when the server refuses, and sends the same key again', async () => {
    const send = vi.spyOn(api, 'createView').mockRejectedValue(new TypeError('Failed to fetch'))
    openNewForm(ALL)
    setFormName('Late')
    expect(await submitForm()).toBeNull()
    expect(await submitForm()).toBeNull()
    expect(useViews.getState().form).toMatchObject({ name: 'Late' })
    expect(send.mock.calls[1]![2]).toBe(send.mock.calls[0]![2])
  })

  it('canceled while it is being sent, does not open what it made', async () => {
    const made = view('v3', { rank: 'z' })
    let answer!: () => void
    vi.spyOn(api, 'createView').mockReturnValue(new Promise((yes) => (answer = () => yes({ view: made, events: [event('view.created', made)] }))))
    openNewForm(ALL)
    setFormName('Late')
    const sent = submitForm()
    cancelForm()
    answer()
    expect(await sent).toBeNull()
  })

  it('needs a name', async () => {
    const send = vi.spyOn(api, 'createView')
    openNewForm(ALL)
    setFormName('   ')
    expect(await submitForm()).toBeNull()
    expect(send).not.toHaveBeenCalled()
  })

  it('edits a view: only what differs is sent', async () => {
    const send = vi.spyOn(api, 'updateView').mockImplementation(async () => ({
      events: [event('view.updated', { id: 'v1', name: { from: 'v1', to: 'Bugs' }, filters: { from: [bugs], to: [bugs, mine] } })],
    }))
    openEditForm(V1)
    expect(useViews.getState().form).toMatchObject({ name: 'v1', filters: [bugs] })
    setFormName('Bugs')
    setFilters(V1, [bugs, mine])
    await submitForm()
    expect(send).toHaveBeenCalledWith('v1', { name: 'Bugs', filters: [bugs, mine] })
    expect(useReplica.getState().view.views.v1).toMatchObject({ name: 'Bugs', filters: [bugs, mine] })
    expect(isChanged('v1')).toBe(false)
  })

  it('keeps the change it was opened over when it is canceled, and takes it in when it is saved', async () => {
    const send = vi.spyOn(api, 'updateView').mockResolvedValue({ events: [] })
    changeDisplay(V1, { layout: 'board' })
    openEditForm(V1)
    cancelForm()
    expect(isChanged('v1')).toBe(true)
    openEditForm(V1)
    await submitForm()
    expect(send).toHaveBeenCalledWith('v1', { display: { layout: 'board' } })
    expect(isChanged('v1')).toBe(false)
  })
})
