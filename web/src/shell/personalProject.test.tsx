import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { closeMenu, useMenu } from '../ui/menu'
import { openIconPicker, useIconPicker } from './IconPicker'
import { openPersonalMenu } from './personalProject'

const anchor = {
  getBoundingClientRect: () => ({ top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0 }),
  setAttribute: () => {},
  removeAttribute: () => {},
} as unknown as Element
const joined = (id: string, kind: 'human' | 'agent', short: string): LogEvent => ({
  seq: id === 'u1' ? 1 : id === 'a1' ? 2 : 3,
  at: 1,
  actor: 'system',
  kind: 'member.joined',
  issue_key: null,
  payload: { id, kind, name: short, short, avatar: 'orbit', email: null, role: null },
})
const personal = (owner: string): LogEvent => ({
  seq: 4,
  at: 2,
  actor: owner,
  kind: 'project.created',
  issue_key: null,
  payload: { id: 'pp', key: 'ANA', name: 'Ana', owner_id: owner },
})

/** What a click on a menu row does: the row's handler runs, then the menu closes. */
const pickRow = (id: string) => {
  useMenu.getState().menu!.onPick(id)
  closeMenu()
}

describe('the menu of a personal project', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [joined('u1', 'human', 'Ana'), joined('a1', 'agent', 'Lark'), personal('u1')])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    closeMenu()
  })
  afterEach(() => {
    closeMenu()
    vi.useRealTimers()
  })

  it('opens the agent picker from "Allowed agents", and ticking an agent invites it', async () => {
    const send = vi.spyOn(api, 'updateProjectAgents').mockResolvedValue({ events: [] })
    openPersonalMenu(useReplica.getState().view.projects.pp!, anchor)
    expect(useMenu.getState().menu!.items.find((i) => i.id === 'invite')?.label).toBe('Allowed agents')
    pickRow('invite')
    await vi.advanceTimersByTimeAsync(0)
    expect(useMenu.getState().menu).toMatchObject({ multi: true, title: 'Allowed agents' })
    expect(useMenu.getState().menu!.items.map((i) => i.label)).toEqual(['All agents', 'Lark'])
    expect(useMenu.getState().menu!.selected()).toEqual([])
    pickRow('a1')
    expect(send).toHaveBeenCalledWith('pp', { invite: ['a1'] })
  })

  it('keeps its lock: no icon to change, and the icon picker does not open on it', () => {
    openPersonalMenu(useReplica.getState().view.projects.pp!, anchor)
    expect(useMenu.getState().menu!.items.map((i) => i.label)).not.toContain('Change icon…')
    useMenu.setState({ menu: null, lastClosed: null })
    openIconPicker('pp', anchor)
    expect(useIconPicker.getState().open).toBeNull()
  })

  it('offers renaming and the recurring list only, to someone who is not the owner', () => {
    useSession.setState({ member: { id: 'a1' } as Member })
    openPersonalMenu(useReplica.getState().view.projects.pp!, anchor)
    expect(useMenu.getState().menu!.items.map((i) => i.id)).toEqual(['rename', 'recurring', 'epics'])
  })
})
