import { describe, expect, it } from 'vitest'
import type { Issue } from '../replica/types'
import type { IssueLink } from '../replica/types'
import { applyFilters, hasFilters, NONE, NO_FILTERS, toggled, useFilters, withoutSubIssues } from './filters'

const issue = (key: string, over: Partial<Issue>): Issue => ({ key, assignee_id: null, epic_id: null, labels: [], ...over }) as Issue

const issues = [
  issue('Z-1', { assignee_id: 'm_ane', epic_id: 'e_v1', labels: ['backend'] }),
  issue('Z-2', { assignee_id: 'm_tenex', labels: ['backend', 'design'] }),
  issue('Z-3', { epic_id: 'e_v1', labels: ['frontend'] }),
  issue('Z-4', {}),
]
const keys = (f: Parameters<typeof applyFilters>[1]) => applyFilters(issues, f).map((i) => i.key)

describe('applyFilters', () => {
  it('keeps everything when nothing is selected', () => expect(keys(NO_FILTERS)).toEqual(['Z-1', 'Z-2', 'Z-3', 'Z-4']))
  it('matches any value within one kind', () => expect(keys({ ...NO_FILTERS, assignee: ['m_ane', 'm_tenex'] })).toEqual(['Z-1', 'Z-2']))
  it('needs every kind to match', () => expect(keys({ ...NO_FILTERS, label: ['backend'], epic: ['e_v1'] })).toEqual(['Z-1']))
  it('matches an issue that has any of the selected labels', () => expect(keys({ ...NO_FILTERS, label: ['design', 'frontend'] })).toEqual(['Z-2', 'Z-3']))
  it('offers "none" for issues without an assignee or an epic', () => {
    expect(keys({ ...NO_FILTERS, assignee: [NONE] })).toEqual(['Z-3', 'Z-4'])
    expect(keys({ ...NO_FILTERS, epic: [NONE] })).toEqual(['Z-2', 'Z-4'])
  })
})

describe('toggled', () => {
  it('adds a value, then removes it', () => {
    const on = toggled(NO_FILTERS, 'label', 'backend')
    expect(on.label).toEqual(['backend'])
    expect(toggled(on, 'label', 'backend').label).toEqual([])
  })
  it('leaves the other kinds alone', () => expect(toggled({ ...NO_FILTERS, epic: ['e_v1'] }, 'label', 'x').epic).toEqual(['e_v1']))
})

describe('hasFilters', () => {
  it('is true once any kind has a value', () => {
    expect(hasFilters(NO_FILTERS)).toBe(false)
    expect(hasFilters(toggled(NO_FILTERS, 'assignee', 'm_ane'))).toBe(true)
  })
})

describe('the selection of the all-projects page', () => {
  it('is kept under its own scope, apart from every project page', () => {
    useFilters.setState({ byProject: {} })
    const { toggle, clear } = useFilters.getState()
    toggle('all', 'assignee', 'm_ane')
    toggle('all', 'label', 'backend')
    toggle('p1', 'label', 'design')
    expect(useFilters.getState().byProject.all).toEqual({ epic: [], assignee: ['m_ane'], label: ['backend'] })
    expect(applyFilters(issues, useFilters.getState().byProject.all!).map((i) => i.key)).toEqual(['Z-1'])
    clear('all')
    expect(useFilters.getState().byProject.all).toEqual(NO_FILTERS)
    expect(useFilters.getState().byProject.p1!.label).toEqual(['design'])
  })
})

describe('withoutSubIssues', () => {
  const links = [{ kind: 'parent', from: 'Z-2', to: 'Z-1' }, { kind: 'blocks', from: 'Z-3', to: 'Z-4' }] as IssueLink[]
  it('drops the issues that have a parent link, and keeps the rest', () => {
    expect(withoutSubIssues(issues, links).map((i) => i.key)).toEqual(['Z-1', 'Z-3', 'Z-4'])
  })
  it('keeps a sub-issue out even when a filter selects it', () => {
    const shown = withoutSubIssues(applyFilters(issues, { ...NO_FILTERS, assignee: ['m_tenex'] }), links)
    expect(shown).toEqual([])
  })
})
