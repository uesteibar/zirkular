import { afterEach, describe, expect, it, vi } from 'vitest'
import type { Workspace, WorkspaceWaiting } from '../api'
import { closeMenu, filterItems, useMenu } from '../ui/menu'
import { useWaiting } from './waiting'
import { openSwitcher } from './WorkspaceSwitcher'
import { useWorkspaces } from './workspaces'

// No window here: a desktop screen stands in for what reads it.
vi.mock('../ui/state', async (original) => ({ ...(await original<object>()), isMobile: () => false }))

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: [] })
const row = (slug: string, unread: number): WorkspaceWaiting => ({ slug, name: slug, role: 'owner', unread, pending: 0 })
const anchor = { getBoundingClientRect: () => ({}) } as Element

afterEach(() => {
  closeMenu()
  useWaiting.setState({ rows: [] })
})

describe('the switcher while it is open', () => {
  it('draws again with the new count when something arrives in another workspace', () => {
    useWorkspaces.setState({ list: [workspace('w1', 'home'), workspace('w2', 'lab')], open: 'w1' })
    openSwitcher(anchor)
    const menu = useMenu.getState().menu!
    const drawn: (number | undefined)[] = []
    const draw = () => drawn.push(filterItems(menu, '').find((x) => x.id === 'w2')?.count)
    draw()
    const stop = menu.onItemsChange?.(draw)
    useWaiting.setState({ rows: [row('lab', 2)] })
    expect(drawn).toEqual([undefined, 2])

    stop?.()
    useWaiting.setState({ rows: [row('lab', 3)] })
    expect(drawn).toHaveLength(2)
  })
})
