// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SERVER_UNREACHABLE, type Workspace } from '../api'
import { useReplica } from '../replica/store'
import { closeMenu, useMenu } from '../ui/menu'
import { useUi } from '../ui/state'
import { Frame } from './Frame'
import { setNavigator } from './navigator'
import { useWaiting } from './waiting'
import { useWorkspaces } from './workspaces'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: [] })
const home = workspace('w1', 'home')
const lab = workspace('w2', 'lab')

let root: Root
let host: HTMLElement

/** The page of `home`, for someone who is in these workspaces. */
function draw(list: Workspace[]) {
  useWorkspaces.setState({ list, open: home.id })
  act(() =>
    root.render(
      <BrowserRouter>
        <Frame workspace={home}>
          <p>The page</p>
        </Frame>
      </BrowserRouter>,
    ),
  )
}

const column = () => host.querySelector('nav[aria-label="Workspaces"]')
const tiles = () => [...(column()?.querySelectorAll('button') ?? [])]
const tile = (name: string) => tiles().find((b) => b.getAttribute('aria-label') === name)!
const click = (el: Element) => act(() => el.dispatchEvent(new MouseEvent('click', { bubbles: true })))

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  window.history.replaceState(null, '', '/home/project/p1/board')
  useReplica.setState({ phase: 'ready' })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  closeMenu()
  useMenu.setState({ lastClosed: null })
  useWaiting.setState({ rows: [] })
  useUi.setState({ newWorkspace: false })
})

describe('the column of workspaces', () => {
  it('is there for more than one workspace, in the order of the list', () => {
    draw([home])
    expect(column()).toBeNull()

    draw([lab, home])
    expect(tiles().map((b) => b.getAttribute('aria-label'))).toEqual(['lab', 'home', 'Create a workspace'])
    expect(tiles().map((b) => b.getAttribute('aria-current'))).toEqual([null, 'true', null])
  })

  it('stays while the next workspace loads, and leaves with the bar when it cannot', () => {
    draw([home, lab])
    act(() => useReplica.setState({ phase: 'loading' }))
    expect(column()).not.toBeNull()
    expect(host.querySelector('.bar')).not.toBeNull()

    act(() => useReplica.setState({ phase: 'failed' }))
    expect(column()).toBeNull()
    expect(host.querySelector('.bar')).toBeNull()
    expect(host.textContent).toContain('The page')
  })

  it('stays when the next one cannot be read for want of the server, so there is a way back', () => {
    draw([home, lab])
    act(() => useReplica.setState({ phase: 'failed', error: SERVER_UNREACHABLE }))
    expect(column()).not.toBeNull()
    act(() => useReplica.setState({ error: null }))
  })

  it('says how much is new in the others, and nothing about the one on screen', () => {
    const waiting = { role: 'owner', pending: 1 } as const
    useWaiting.setState({ rows: [{ ...waiting, slug: 'home', name: 'home', unread: 4 }, { ...waiting, slug: 'lab', name: 'lab', unread: 2 }] })
    draw([home, lab])
    expect(tiles().map((b) => b.getAttribute('aria-label'))).toEqual(['home', 'lab, 3 new', 'Create a workspace'])
  })

  it('tells the name, the key and what is new to someone who points at one', () => {
    vi.useFakeTimers()
    useWaiting.setState({ rows: [{ role: 'owner', slug: 'lab', name: 'lab', pending: 2, unread: 0 }] })
    draw([home, lab])
    act(() => {
      tile('lab, 2 new').dispatchEvent(new MouseEvent('mouseover', { bubbles: true }))
      vi.runAllTimers()
    })
    const tip = document.querySelector('[role="tooltip"]')!
    expect([...tip.childNodes].map((n) => n.textContent)).toEqual(['lab', 'G then 2', '2 new'])
    vi.useRealTimers()
  })

  it('opens another workspace on the same kind of page, and the menu of the one on screen', () => {
    const went = vi.fn()
    draw([home, lab])
    setNavigator(went)

    click(tile('lab'))
    expect(went.mock.calls).toEqual([['/lab/my']])
    click(tile('home'))
    expect(went).toHaveBeenCalledTimes(1)
    expect(useMenu.getState().menu?.items.map((x) => x.label)).toContain('Workspace settings')
  })

  it('ends with a button that makes one', () => {
    draw([home, lab])
    click(tile('Create a workspace'))
    expect(useUi.getState().newWorkspace).toBe(true)
  })
})
