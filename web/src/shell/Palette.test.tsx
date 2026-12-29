// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type Project, type View } from '../replica/types'
import { useUi } from '../ui/state'
import { Palette } from './Palette'
import { path } from './routes'

const totals = vi.hoisted(() => ({ decisions: 0, mentions: 0 }))
vi.mock('../views/inbox/SegmentBar', () => ({ useInboxTotals: () => ({ ...totals }) }))

let root: Root
let host: HTMLElement

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  totals.decisions = 0
  totals.mentions = 0
  // jsdom has no layout: the palette scrolls the selected row into view, which only a browser can do.
  Element.prototype.scrollIntoView = () => {}
  useUi.setState({ palette: true })
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  useUi.setState({ palette: false })
})

/** Where the app is now, as the router has it. */
function Where() {
  return <div data-testid="where">{useLocation().pathname}</div>
}

const screen = (rows: { decisions: number; mentions: number }) => {
  Object.assign(totals, rows)
  act(() => root.render(<MemoryRouter><Palette /><Where /></MemoryRouter>))
}

const where = () => host.querySelector('[data-testid="where"]')!.textContent
const sections = () => [...host.querySelectorAll('.pal-sec')].map((s) => s.textContent)
const rowTexts = () => [...host.querySelectorAll('.pal-item')].map((r) => r.textContent)
const selected = () => host.querySelector('.pal-item.on')?.textContent

const press = (key: string) =>
  act(() => {
    host.querySelector('.palette')!.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true }))
  })

/** Types the way a person does: the input's own value, then its input event. */
const type = (text: string) => {
  const input = host.querySelector<HTMLInputElement>('#pal-q')!
  const setValue = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  act(() => {
    setValue.call(input, text)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
}

describe('what waits for you, in the palette', () => {
  it('lists the waiting rows first, and selects the first one when it opens', () => {
    screen({ decisions: 2, mentions: 1 })

    expect(sections()[0]).toBe('Waiting for you')
    expect(rowTexts().slice(0, 2)).toEqual(['2 open decisions', '1 unread mention'])
    expect(selected()).toBe('2 open decisions')
  })

  it('opens the Inbox on the decisions when Enter is pressed on their row', () => {
    screen({ decisions: 2, mentions: 0 })

    press('Enter')

    expect(where()).toBe(path.decisions())
    expect(useUi.getState().palette).toBe(false)
  })

  it('opens the Inbox on the mentions when their row is clicked', () => {
    screen({ decisions: 0, mentions: 1 })

    act(() => host.querySelector<HTMLElement>('.pal-item')!.click())

    expect(where()).toBe(path.inbox())
  })

  it('keeps the selection on its row when a row above it leaves while the palette is open', () => {
    screen({ decisions: 2, mentions: 1 })
    press('ArrowDown')
    expect(selected()).toBe('1 unread mention')

    screen({ decisions: 0, mentions: 1 })

    expect(selected()).toBe('1 unread mention')
    press('Enter')
    expect(where()).toBe(path.inbox())
  })

  it('keeps a waiting row, and only that row, while the query matches its label', () => {
    screen({ decisions: 2, mentions: 1 })

    type('unread')

    expect(sections()[0]).toBe('Waiting for you')
    expect(rowTexts()[0]).toBe('1 unread mention')
    expect(rowTexts()).not.toContain('2 open decisions')
  })

  it('shows no waiting row when the query matches none of them', () => {
    screen({ decisions: 2, mentions: 1 })

    type('zzz')

    expect(sections()).not.toContain('Waiting for you')
    expect(host.querySelector('.list-foot')?.textContent).toBe('No matches.')
  })

  it('leaves the palette as it was when nothing waits', () => {
    screen({ decisions: 0, mentions: 0 })

    expect(sections()).not.toContain('Waiting for you')
    expect(sections()[0]).toBe('Commands')
    expect(selected()).toBe(rowTexts()[0])
  })
})

describe('a saved view in the palette', () => {
  const project: Project = { id: 'p_zir', key: 'ZIR', name: 'Zirkular', next_number: 1, created_at: 1 }
  const view: View = {
    id: 'v_bugs',
    project_id: 'p_zir',
    name: 'Bugs',
    filters: [],
    display: { layout: 'list', group: 'none', daily_group: 'status', done: false, canceled: false, sub_issues: true },
    rank: 'a',
    maker_id: 'u',
    created_at: 0,
  }
  const before = useReplica.getState().view
  beforeEach(() => useReplica.setState({ view: { ...EMPTY_REPLICA, projects: { p_zir: project }, views: { v_bugs: view } } }))
  afterEach(() => useReplica.setState({ view: before }))

  it('reads Project › View and opens the address of the view', () => {
    screen({ decisions: 0, mentions: 0 })

    type('bugs')

    expect(sections()).toEqual(['Views'])
    expect([...host.querySelectorAll('.pal-item .r-title')].map((t) => t.textContent)).toEqual(['Zirkular›Bugs'])
    press('Enter')
    expect(where()).toBe(path.view('p_zir', 'v_bugs'))
    expect(useUi.getState().palette).toBe(false)
  })
})
