// @vitest-environment jsdom
import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { Workspace, WorkspaceWaiting } from '../api'
import { closeMenu, filterItems, useMenu } from '../ui/menu'
import { useAppWindow } from './appWindow'
import { MoreTab, openMore } from './MoreTab'
import { useWaiting } from './waiting'
import { useWorkspaces } from './workspaces'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: [] })
const row = (slug: string, unread: number): WorkspaceWaiting => ({ slug, name: slug, role: 'owner', unread, pending: 0 })
const home = workspace('w1', 'home')
const lab = workspace('w2', 'lab')
const anchor = { getBoundingClientRect: () => ({}) } as Element

afterEach(() => {
  closeMenu()
  useMenu.setState({ lastClosed: null })
  useWaiting.setState({ rows: [] })
  useAppWindow.setState({ os: null })
  vi.unstubAllGlobals()
})

describe('the More tab of a phone', () => {
  /** A static render reads each store's initial state, so what waits goes there. */
  const tab = (rows: WorkspaceWaiting[]) => {
    Object.assign(useWorkspaces.getInitialState(), { list: [home, lab], open: home.id })
    Object.assign(useWaiting.getInitialState(), { rows })
    const html = renderToStaticMarkup(<MoreTab on={false} />)
    return { dot: html.includes('ws-dot'), name: /aria-label="([^"]*)"/.exec(html)?.[1] }
  }

  it('has a dot when another workspace has something new, and says so to a screen reader', () => {
    expect(tab([row('home', 0), row('lab', 3)])).toEqual({ dot: true, name: 'More, new in another workspace' })
  })

  it('has none for what is new in the workspace on screen', () => {
    expect(tab([row('home', 3), row('lab', 0)])).toEqual({ dot: false, name: 'More' })
  })
})

describe('the menu of the More tab', () => {
  /** Its rows as they are drawn: a line before the ones that start a set. */
  const rows = (list: Workspace[]) => {
    useWorkspaces.setState({ list, open: home.id })
    openMore(anchor)
    return filterItems(useMenu.getState().menu!, '').flatMap((x) => [...(x.divided ? ['—'] : []), x.count ? `${x.label} ${x.count}` : x.label])
  }

  it('starts with my workspaces, and how much is new in the others', () => {
    useWaiting.setState({ rows: [row('home', 1), row('lab', 2)] })
    expect(rows([home, lab])).toEqual(['home', 'lab 2', 'home settings', 'Create a workspace', '—', 'Members', 'Profile'])
  })

  it('draws again with the new count when something arrives in another workspace, until it closes', () => {
    useWorkspaces.setState({ list: [home, lab], open: home.id })
    openMore(anchor)
    const menu = useMenu.getState().menu!
    const drawn: (number | undefined)[] = []
    const draw = () => drawn.push(filterItems(menu, '').find((x) => x.id === lab.id)?.count)
    draw()
    const stop = menu.onItemsChange?.(draw)
    useWaiting.setState({ rows: [row('lab', 2)] })
    expect(drawn).toEqual([undefined, 2])

    stop?.()
    useWaiting.setState({ rows: [row('lab', 3)] })
    expect(drawn).toHaveLength(2)
  })

  // A narrow window of the Linux app: no sidebar, so no account menu, and its menu bar is hidden.
  it('ends with the way to another server in the Linux app', () => {
    useAppWindow.setState({ os: 'linux' })
    const invoke = vi.fn(() => Promise.resolve())
    vi.stubGlobal('__TAURI_INTERNALS__', { invoke })

    expect(rows([home]).at(-1)).toBe('Change server…')
    const menu = useMenu.getState().menu!
    void menu.onPick(menu.items.at(-1)!.id)
    expect(invoke.mock.calls).toEqual([['change_server']])
  })

  it('has no list of workspaces when I am in one', () => {
    expect(rows([home])).toEqual(['home settings', 'Create a workspace', '—', 'Members', 'Profile'])
  })
})
