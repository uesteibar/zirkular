// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { useUi } from '../ui/state'
import { NewIssue } from './NewIssue'
import { Palette } from './Palette'
import { setCurrentWorkspace } from './workspace'

vi.mock('../views/inbox/SegmentBar', () => ({ useInboxTotals: () => ({ decisions: 0, mentions: 0 }) }))

let root: Root
let host: HTMLElement

const project: LogEvent = { seq: 1, at: 1, actor: 'u1', kind: 'project.created', issue_key: null, payload: { id: 'p1', key: 'ACME', name: 'Acme' } }

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  const base = applyEvents(EMPTY_REPLICA, [project])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  setCurrentWorkspace('home')
  // jsdom has no layout: the palette scrolls its selected row into view, which only a browser can do.
  Element.prototype.scrollIntoView = () => {}
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  useUi.setState({ newIssue: null, palette: false, toast: null } as never)
  setCurrentWorkspace('')
})

/** Mounts the layers the way the shell does: the palette exists only while it is open. */
function Shell() {
  const palette = useUi((s) => s.palette)
  return (
    <>
      <NewIssue />
      {palette && <Palette />}
    </>
  )
}

const escape = (target: Element) =>
  act(() => void target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })))

describe('Escape over New issue', () => {
  it('closes the command palette and leaves New issue open; the next Escape closes New issue', async () => {
    useUi.getState().openNewIssue('todo')
    useUi.setState({ palette: true })
    await act(async () =>
      root.render(
        <MemoryRouter>
          <Shell />
        </MemoryRouter>,
      ),
    )
    const typing = host.querySelector('#pal-q')!

    escape(typing)
    expect(useUi.getState().palette).toBe(false)
    expect(useUi.getState().newIssue).not.toBeNull()

    escape(document.body)
    expect(useUi.getState().newIssue).toBeNull()
  })
})
