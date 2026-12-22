import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, describe, expect, it } from 'vitest'
import type { Workspace, WorkspaceWaiting } from '../api'
import { closeMenu, filterItems, useMenu } from '../ui/menu'
import { useWaiting } from './waiting'
import { openSwitcher, WorkspaceButton } from './WorkspaceSwitcher'
import { useWorkspaces } from './workspaces'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: [] })
const row = (slug: string, unread: number): WorkspaceWaiting => ({ slug, name: slug, role: 'owner', unread, pending: 0 })
const anchor = { getBoundingClientRect: () => ({}) } as Element

/** A static render reads each store's initial state, so what waits goes there. */
const closed = (rows: WorkspaceWaiting[]) => {
  Object.assign(useWorkspaces.getInitialState(), { list: [workspace('w1', 'home'), workspace('w2', 'lab')], open: 'w1' })
  Object.assign(useWaiting.getInitialState(), { rows })
  const html = renderToStaticMarkup(<WorkspaceButton />)
  return { dot: html.includes('New in another workspace'), text: html.replace(/<span class="ws-chip.*?<\/span>/, '').replace(/<[^>]*>/g, '') }
}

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

describe('the closed switcher', () => {
  it('has a dot when another workspace has something new, and leaves how much to the menu', () => {
    expect(closed([row('home', 0), row('lab', 3)])).toEqual({ dot: true, text: 'home' })
  })

  it('has none for what is new in the workspace on screen', () => {
    expect(closed([row('home', 3), row('lab', 0)])).toEqual({ dot: false, text: 'home' })
  })
})
