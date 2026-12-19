import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../api'
import { ALL_AGENTS_ROW } from '../replica/agentAccess'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { closeMenu, useMenu } from '../ui/menu'
import { openProjectMenu } from './projectMenu'
import { setNavigator } from './navigator'
import { path } from './routes'

const anchor = {
  getBoundingClientRect: () => ({ top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0 }),
  setAttribute: () => {},
  removeAttribute: () => {},
} as unknown as Element
let seq = 0
const event = (kind: string, payload: object): LogEvent => ({ seq: ++seq, at: seq, actor: 'system', kind, issue_key: null, payload })
const joined = (id: string, kind: 'human' | 'agent') => event('member.joined', { id, kind, name: id, short: id, avatar: 'orbit', email: null, role: null })

/** What a click on a menu row does: the row's handler runs, then the menu closes unless it picks many. */
const pickRow = (id: string) => {
  const menu = useMenu.getState().menu!
  menu.onPick(id)
  if (!menu.multi) closeMenu()
}
const menu = () => useMenu.getState().menu!

describe('the menu of a shared project', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [
      joined('u1', 'human'),
      joined('a1', 'agent'),
      joined('a2', 'agent'),
      event('project.created', { id: 'p1', key: 'OPS', name: 'Ops' }),
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1', kind: 'human' } as Member })
    useMenu.setState({ menu: null, lastClosed: null })
  })
  afterEach(() => {
    closeMenu()
    vi.useRealTimers()
  })

  it('offers Allowed agents between Rename and Delete project… to a human, and not to an agent', () => {
    openProjectMenu('p1', anchor)
    expect(menu().items.map((i) => i.label)).toEqual(['Rename', 'Allowed agents', 'Delete project…'])
    useMenu.setState({ menu: null, lastClosed: null })
    useSession.setState({ member: { id: 'a1', kind: 'agent' } as Member })
    openProjectMenu('p1', anchor)
    expect(menu().items.map((i) => i.label)).toEqual(['Rename', 'Delete project…'])
  })

  it('opens a picker with All agents first, all ticked; unticking one agent leaves it to the others in one request', async () => {
    const send = vi.spyOn(api, 'updateProjectAgents').mockResolvedValue({ events: [] })
    openProjectMenu('p1', anchor)
    pickRow(menu().items.find((i) => i.label === 'Allowed agents')!.id)
    await vi.advanceTimersByTimeAsync(0)
    expect(menu()).toMatchObject({ multi: true, title: 'Allowed agents' })
    expect(menu().items.map((i) => i.id)).toEqual([ALL_AGENTS_ROW, 'a1', 'a2'])
    expect(menu().selected()).toEqual([ALL_AGENTS_ROW, 'a1', 'a2'])
    pickRow('a1')
    expect(send).toHaveBeenCalledWith('p1', { remove: ['a1'] })
    expect(menu().selected()).toEqual(['a2'])
    pickRow(ALL_AGENTS_ROW)
    expect(send).toHaveBeenLastCalledWith('p1', { agent_access: 'all' })
  })
})

describe('the Archived epics item of a project menu', () => {
  const setWidth = (w: number) => vi.stubGlobal('window', { innerWidth: w })
  const labels = () => menu().items.map((i) => i.label)
  const withEpic = (archived: boolean) => {
    const base = applyEvents(EMPTY_REPLICA, [
      joined('u1', 'human'),
      event('project.created', { id: 'p1', key: 'OPS', name: 'Ops' }),
      event('epic.created', { id: 'e1', project_id: 'p1', name: 'Old', description: '' }),
      ...(archived ? [event('epic.updated', { id: 'e1', archived: true })] : []),
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1', kind: 'human' } as Member })
    useMenu.setState({ menu: null, lastClosed: null })
  }
  afterEach(() => {
    closeMenu()
    vi.unstubAllGlobals()
  })

  it('shows on a phone with the count, only when there are archived epics, and opens the list', () => {
    setWidth(390)
    const go = vi.fn()
    setNavigator(go)
    withEpic(false)
    openProjectMenu('p1', anchor)
    expect(labels()).toEqual(['Rename', 'Allowed agents', 'Delete project…'])
    closeMenu()
    withEpic(true)
    openProjectMenu('p1', anchor)
    expect(labels()).toContain('Archived epics (1)')
    pickRow(menu().items.find((i) => i.label === 'Archived epics (1)')!.id)
    expect(go).toHaveBeenCalledWith(path.archivedEpics('p1'))
  })

  it('stays out of the menu on a desktop, where the sidebar row is the way in', () => {
    setWidth(1440)
    withEpic(true)
    openProjectMenu('p1', anchor)
    expect(labels()).not.toContain('Archived epics (1)')
  })
})
