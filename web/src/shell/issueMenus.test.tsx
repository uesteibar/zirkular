import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { closeMenu, useMenu } from '../ui/menu'
import { useUi } from '../ui/state'
import { issueMenuConfig, openIssueMenu } from './issueMenus'

const ev = (seq: number, kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq, at: seq, actor: 'u1', kind, issue_key, payload })
const rect = (top: number, left: number, width: number, height: number) =>
  ({ top, left, width, height, right: left + width, bottom: top + height, x: left, y: top }) as DOMRect

describe('a property menu opened from a card', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [
      ev(1, 'project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      ev(2, 'issue.created', { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: ['ui'], rank: 'V' }, 'ZIR-1'),
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  })
  afterEach(() => {
    closeMenu()
    useMenu.setState({ lastClosed: null })
  })

  it('hangs from the control that was clicked, not from the card', () => {
    const card = { getBoundingClientRect: () => rect(100, 40, 340, 120) }
    const chip = {
      closest: (sel: string) => (sel === '.kcard' ? card : null),
      getBoundingClientRect: () => rect(180, 150, 80, 24),
      setAttribute: () => {},
      removeAttribute: () => {},
    } as unknown as Element

    openIssueMenu('labels', 'ZIR-1', chip)

    expect(useMenu.getState().menu?.anchor).toEqual(rect(180, 150, 80, 24))
  })
})

describe('the assignee menu', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [
      ev(1, 'member.joined', { id: 'u1', name: 'Ane', short: 'Ane', kind: 'human' }),
      ev(2, 'project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      ev(3, 'issue.created', { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' }, 'ZIR-1'),
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1', kind: 'human' } as Member })
    useUi.setState({ connect: false })
  })

  it('ends with the way to a new agent, apart from the people, and picking it assigns nothing', () => {
    const menu = issueMenuConfig('assignee', 'ZIR-1')!
    const last = menu.itemsNow!('').at(-1)!
    expect(last).toMatchObject({ label: 'Connect an agent…', divided: true })
    expect(menu.items.at(-1)!.id).toBe(last.id)

    menu.onPick(last.id)

    expect(useUi.getState().connect).toBe(true)
    expect(useReplica.getState().overlays).toEqual([])
  })
})

describe('the “Move to project” picker', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [
      ev(1, 'project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      ev(2, 'project.created', { id: 'p2', key: 'WEB', name: 'Website' }),
      ev(3, 'project.created', { id: 'p3', key: 'ME', name: 'Personal', owner_id: 'u1' }),
      ev(4, 'issue.created', { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' }, 'ZIR-1'),
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1', kind: 'human' } as Member })
  })

  it('lists my projects, my own first, with the one the issue is in ticked', () => {
    const picker = issueMenuConfig('project', 'ZIR-1')!

    expect(picker.title).toBe('Move ZIR-1 to…')
    expect(picker.items.map((i) => [i.id, i.label, i.hint])).toEqual([
      ['p3', 'Personal', 'ME'],
      ['p1', 'Zirkular', 'ZIR'],
      ['p2', 'Website', 'WEB'],
    ])
    expect(picker.selected()).toEqual(['p1'])
  })
})
