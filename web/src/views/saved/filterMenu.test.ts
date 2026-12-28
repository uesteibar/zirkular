import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { applyEvents } from '../../replica/reducer'
import { useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type FilterField, type LogEvent, type ViewFilter } from '../../replica/types'
import { closeMenu, filterItems, useMenu } from '../../ui/menu'
import { openFilterMenu, openValuesMenu, type FilterTarget } from './filterMenu'
import { opText, valueText } from './values'

const anchor = { getBoundingClientRect: () => ({ top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0 }) } as unknown as Element
let seq = 0
const event = (kind: string, payload: object): LogEvent => ({ seq: ++seq, at: seq, actor: 'system', kind, issue_key: null, payload })
const joined = (id: string, name: string, kind: 'human' | 'agent') => event('member.joined', { id, kind, name, short: name, avatar: 'orbit', email: null, role: null })

let filters: ViewFilter[]
const project: FilterTarget = { sig: 'p1', projectId: 'p1', get: () => filters, set: (to) => void (filters = to) }

const menu = () => useMenu.getState().menu!
const rows = (typed = '') => filterItems(menu(), typed)
const labels = (typed?: string) => rows(typed).map((x) => x.label)
/** What a click on a row does: its handler, and the menu closes unless it picks many or opens another list. */
const pick = (label: string, typed = '') => {
  const row = rows(typed).find((x) => x.label === label)!
  const m = menu()
  m.onPick(row.id)
  if (!row.stays && !m.multi) closeMenu()
}
const ticked = () => rows().filter((x) => menu().selected().includes(x.id)).map((x) => x.label)

beforeEach(() => {
  seq = 0
  filters = []
  useMenu.setState({ menu: null, lastClosed: null })
  const base = applyEvents(EMPTY_REPLICA, [
    joined('u1', 'Ane', 'human'),
    joined('u2', 'Unai', 'human'),
    joined('a1', 'Scout', 'agent'),
    event('member.revoked', { id: 'u2' }),
    event('project.created', { id: 'p1', key: 'OPS', name: 'Ops' }),
    event('epic.created', { id: 'old', project_id: 'p1', name: 'Launch', description: '' }),
    event('epic.updated', { id: 'old', archived: true }),
    event('epic.created', { id: 'live', project_id: 'p1', name: 'Search', description: '' }),
    event('label.created', { name: 'Bug' }),
  ])
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
})
afterEach(closeMenu)

describe('the Filter menu', () => {
  it('lists the fields, and each opens its values, which it ticks and unticks while it stays open', () => {
    openFilterMenu(anchor, project)
    expect(labels()).toEqual(['Status', 'Assignee', 'Epic', 'Label', 'Due date', 'Complexity'])
    pick('Assignee')
    expect(menu().title).toBe('Assignee')
    expect(labels()).toEqual(['Me', 'No assignee', 'Ane', 'Scout'])
    pick('Me')
    pick('Scout')
    expect(filters).toEqual([{ field: 'assignee', op: 'is', values: ['me', 'a1'] }])
    expect(ticked()).toEqual(['Me', 'Scout'])
    pick('Me')
    expect(ticked()).toEqual(['Scout'])
    menu().onBack!()
    expect(menu().title).toBe('Filter')
    expect(rows().find((x) => x.label === 'Assignee')).toMatchObject({ count: 1 })
  })

  it('finds a value of any field from the first list', () => {
    openFilterMenu(anchor, project)
    expect(rows('sea').map((x) => [x.label, x.note])).toEqual([['Search', 'Epic']])
    pick('Search', 'sea')
    expect(filters).toEqual([{ field: 'epic', op: 'is', values: ['live'] }])
    expect(labels('due date')).toEqual(['Overdue', 'Today', 'Next 7 days', 'No due date'])
  })

  it('has no Epic where there is no project', () => {
    openFilterMenu(anchor, { ...project, projectId: undefined })
    expect(labels()).not.toContain('Epic')
    expect(labels('search')).toEqual([])
  })
})

describe('the values of a field', () => {
  const values = (field: FilterField) => (openValuesMenu(anchor, project, field), labels())

  it.each<[FilterField, string[]]>([
    ['status', ['Backlog', 'Todo', 'In progress', 'Waiting', 'In review', 'Done', 'Canceled']],
    ['epic', ['No epic', 'Search', 'Launch (archived)']],
    ['label', ['No label', 'Bug']],
    ['complexity', ['Trivial', 'Mid', 'Deep', 'No complexity']],
  ])('of %s', (field, expected) => expect(values(field)).toEqual(expected))

  it('hold what is gone while the filter names it, so that it can be unticked', () => {
    filters = [{ field: 'epic', op: 'is', values: ['gone', 'live'] }]
    expect(values('epic')).toEqual(['No epic', 'Search', 'Launch (archived)', 'Deleted epic'])
    pick('Deleted epic')
    expect(filters).toEqual([{ field: 'epic', op: 'is', values: ['live'] }])
    closeMenu()
    useMenu.setState({ lastClosed: null })
    filters = [{ field: 'assignee', op: 'is', values: ['u2'] }]
    expect(values('assignee')).toContain('Someone who left')
  })

  it('know a label whatever its case', () => {
    filters = [{ field: 'label', op: 'is', values: ['bug'] }]
    values('label')
    expect(ticked()).toEqual(['Bug'])
    pick('Bug')
    expect(filters).toEqual([])
  })
})

describe('the words of a chip', () => {
  const said = (field: FilterField, op: ViewFilter['op'], ...values: string[]) => {
    const f = { field, op, values }
    return `${opText(f)} ${valueText(useReplica.getState().view, f, 'p1')}`
  }
  it.each([
    [said, ['label', 'is', 'Bug'], 'is Bug'],
    [said, ['label', 'is_not', 'none'], 'is not No label'],
    [said, ['assignee', 'is', 'me', 'a1'], 'is any of Me, Scout'],
    [said, ['assignee', 'is_not', 'me', 'a1', 'none'], 'is none of 3 people'],
    [said, ['epic', 'is', 'gone', 'old'], 'is any of Deleted epic, Launch'],
    [said, ['label', 'is', 'a', 'b', 'c', 'd'], 'is any of 4 labels'],
    [said, ['due', 'is', 'next_7_days'], 'is Next 7 days'],
  ] as const)('%#: names up to two values, and counts more', (say, args, text) => expect(say(...(args as unknown as Parameters<typeof said>))).toBe(text))
})
