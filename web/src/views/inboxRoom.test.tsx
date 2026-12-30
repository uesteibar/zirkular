// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { BarSlotsContext } from '../shell/barSlots'
import { useGlobalKeys } from '../shell/keys'
import { setCurrentWorkspace } from '../shell/workspace'
import { TWO_COLUMNS_MIN_PX } from '../ui/room'
import { resetToasts } from '../ui/toast'
import { Decisions } from './Decisions'
import { forgetDrafts } from './decision/draft'
import { Inbox } from './inbox/Inbox'
import type { InboxRow } from './inbox/rows'
import { useInbox } from './inbox/store'
import { RECEIPT_MS } from './inboxReceipt'
import { RECEIPT_FOLD_MS } from './Receipt'
import { KEY_GUARD_MS } from './keyGuard'

vi.mock('../ui/state', async (original) => ({ ...(await original<object>()), reducedMotion: () => true }))
vi.mock('./Issue', () => ({ IssueBody: ({ issue }: { issue: { key: string } }) => <div className="stub-issue">{issue.key}</div> }))

const WIDE = TWO_COLUMNS_MIN_PX
const NARROW = TWO_COLUMNS_MIN_PX - 1
const DESKTOP_WINDOW = 1024
const PHONE_WINDOW = 390

/** jsdom has no layout: the room of the Inbox is whatever the test says it is. */
let room = WIDE
let resized = new Set<() => void>()
class FakeResizeObserver {
  callback: () => void
  constructor(callback: () => void) {
    this.callback = callback
  }
  observe() {
    resized.add(this.callback)
  }
  disconnect() {
    resized.delete(this.callback)
  }
}
const resize = (px: number) =>
  act(async () => {
    room = px
    for (const notify of resized) notify()
  })

const created = (seq: number, number: number): LogEvent => ({
  seq,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: `ACM-${number}`,
  payload: { project_id: 'p1', number, epic_id: null, title: `Issue ${number}`, description: '', status: 'todo', assignee_id: null, labels: [], rank: `V${number}` },
})
const BLOCKS = [{ type: 'choice', id: 'plan', options: [{ id: '1', label: 'Alpha' }, { id: '2', label: 'Beta' }] }]
const asked = (seq: number, id: string, issue_key: string): LogEvent => ({ seq, at: 2_000 + seq, actor: 'a1', kind: 'request.created', issue_key, payload: { id, to: 'u1', title: `Which ${id}?`, blocks: BLOCKS } })

function ask(...requests: [id: string, issue: number][]) {
  const events = [created(1, 1), created(2, 2), created(3, 3), ...requests.map(([id, n], i) => asked(4 + i, id, `ACM-${n}`))]
  const base = applyEvents(EMPTY_REPLICA, events)
  useReplica.setState({ base, view: base, overlays: [], held: [], phase: 'ready', live: true, caughtUp: true })
}

const row = (n: number): InboxRow => {
  const latest = { seq: 10 - n, at: 1_000, actor: 'a1', kind: 'mention' as const, comment_id: `c${n}` }
  return { issue_key: `ACM-${n}`, latest, text: 'Look', count: 1, unread: false, read_through: latest.seq, archived_through: 0, notifications: [latest] }
}

let root: Root
let host: HTMLElement
let bar: HTMLElement
let at = ''

function Where() {
  at = useLocation().pathname
  return null
}
function Keys() {
  useGlobalKeys()
  return null
}

const mount = (start: string) =>
  act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    bar = document.body.appendChild(document.createElement('div'))
    const title = bar.appendChild(document.createElement('div'))
    const actions = bar.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <MemoryRouter initialEntries={[start]}>
        <BarSlotsContext value={window.innerWidth === PHONE_WINDOW ? null : { title, actions }}>
          <Keys />
          <Where />
          <Routes>
            <Route path="/acme/decisions/:id?" element={<Decisions />} />
            <Route path="/acme/inbox/:key?" element={<Inbox />} />
          </Routes>
        </BarSlotsContext>
      </MemoryRouter>,
    )
  })

const inbox = () => host.querySelector('.inbox')!
const oneColumn = () => inbox().classList.contains('one')
const itemOpen = () => inbox().classList.contains('has-sel')
const title = () => host.querySelector('.ib-detail .rq-title')?.textContent
const detail = () => host.querySelector('.ib-detail')!
const receipt = () => host.querySelector('.rq-receipt')
const barBack = () => bar.querySelector<HTMLElement>('[aria-label="Back"]')
const click = (el: Element | null | undefined) => act(async () => (el as HTMLElement).click())
const press = (key: string) =>
  act(async () => {
    vi.advanceTimersByTime(KEY_GUARD_MS)
    document.body.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }))
  })
const option = (label: string) => [...host.querySelectorAll('.rq-block.choice [role="radio"]')].find((o) => o.textContent!.includes(label))
/** One tap on an option answers a request with a single choice. */
const answer = async () => {
  await click(option('Beta'))
  await act(async () => void (await vi.advanceTimersByTimeAsync(1_000)))
}
const undo = () => click(host.querySelector('.rq-receipt-undo'))
const receiptLeaves = () => act(async () => void (await vi.advanceTimersByTimeAsync(RECEIPT_MS + RECEIPT_FOLD_MS)))

beforeEach(() => {
  vi.useFakeTimers()
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  Element.prototype.scrollIntoView = () => {}
  room = WIDE
  resized = new Set()
  vi.stubGlobal('ResizeObserver', FakeResizeObserver)
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockImplementation(function (this: HTMLElement) {
    return this.classList.contains('inbox') ? room : 0
  })
  window.innerWidth = DESKTOP_WINDOW
  window.matchMedia = ((query: string) => ({
    matches: query.startsWith('(max-width') && window.innerWidth === PHONE_WINDOW,
    addEventListener() {},
    removeEventListener() {},
  })) as unknown as typeof window.matchMedia
  useSession.setState({ member: { id: 'u1' } as Member })
  ask(['r1', 1], ['r2', 2])
  useInbox.setState({ rows: [row(1), row(2)], loaded: true })
  resetToasts()
  forgetDrafts()
  setCurrentWorkspace('acme')
  vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: 8_000 } as never)
  vi.spyOn(api, 'markInbox').mockImplementation(async () => ({ rows: useInbox.getState().rows, events: [] }) as never)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  bar.remove()
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('Decisions with room for one column', () => {
  it('shows the list and opens nothing by itself', async () => {
    room = NARROW
    await mount('/acme/decisions')
    expect([oneColumn(), itemOpen(), title()]).toEqual([true, false, undefined])
  })

  it('shows both columns from 900 px on, with the newest request open', async () => {
    await mount('/acme/decisions')
    expect([oneColumn(), title()]).toEqual([false, 'Which r2?'])
  })

  it('shows an open request alone, with an arrow in the bar back to the list', async () => {
    room = NARROW
    await mount('/acme/decisions/r1')
    expect([itemOpen(), title()]).toEqual([true, 'Which r1?'])
    await click(barBack())
    expect([at, itemOpen(), barBack()]).toEqual(['/acme/decisions', false, null])
  })

  it('returns to the list on Escape', async () => {
    room = NARROW
    await mount('/acme/decisions/r1')
    await press('Escape')
    expect([at, itemOpen()]).toEqual(['/acme/decisions', false])
  })

  it('opens the newest with J from the list, then steps with J and K', async () => {
    room = NARROW
    await mount('/acme/decisions')
    await press('j')
    expect(at).toBe('/acme/decisions/r2')
    await press('j')
    expect(at).toBe('/acme/decisions/r1')
    await press('k')
    expect(at).toBe('/acme/decisions/r2')
  })

  it('opens the next request under the receipt after an answer, and Undo brings the answered one back', async () => {
    room = NARROW
    vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [] } as never)
    await mount('/acme/decisions/r1')
    await answer()
    expect([at, title(), !!receipt()]).toEqual(['/acme/decisions/r2', 'Which r2?', true])
    await undo()
    expect([at, title()]).toEqual(['/acme/decisions/r1', 'Which r1?'])
  })

  it('keeps the receipt on the empty inbox after the last answer, then goes to the list', async () => {
    room = NARROW
    ask(['r1', 1])
    await mount('/acme/decisions/r1')
    await answer()
    expect([itemOpen(), !!receipt(), detail().querySelector('h2')?.textContent]).toEqual([true, true, 'All clear'])
    await receiptLeaves()
    expect([at, itemOpen(), receipt()]).toEqual(['/acme/decisions', false, null])
  })

  it('keeps the receipt after the last answer when the room grows', async () => {
    room = NARROW
    ask(['r1', 1])
    await mount('/acme/decisions/r1')
    await answer()
    await resize(WIDE)
    expect(!!receipt()).toBe(true)
  })

  it('follows the room live and keeps the open request', async () => {
    await mount('/acme/decisions/r2')
    await resize(NARROW)
    expect([oneColumn(), itemOpen(), title()]).toEqual([true, true, 'Which r2?'])
    await resize(WIDE)
    expect([oneColumn(), title()]).toEqual([false, 'Which r2?'])
  })

  it('shows the list when the room shrinks with nothing chosen in the address', async () => {
    await mount('/acme/decisions')
    await resize(NARROW)
    expect([at, itemOpen(), title()]).toEqual(['/acme/decisions', false, undefined])
  })

  it('leaves a phone as it was: no desktop arrow, no layout of its own', async () => {
    window.innerWidth = PHONE_WINDOW
    room = PHONE_WINDOW
    await mount('/acme/decisions/r1')
    expect(oneColumn()).toBe(false)
    expect(host.querySelectorAll('[aria-label="Back"]')).toHaveLength(1)
    expect(host.querySelector('.rq-hints')).toBeNull()
  })

  it('keeps the key hints of a desktop', async () => {
    room = NARROW
    await mount('/acme/decisions/r1')
    expect(host.querySelector('.rq-hints')).not.toBeNull()
  })
})

describe('Decisions with room for two columns', () => {
  it('keeps the request on screen when a newer one arrives', async () => {
    await mount('/acme/decisions')
    expect(title()).toBe('Which r2?')
    await act(async () => ask(['r1', 1], ['r2', 2], ['r3', 3]))
    expect([at, title()]).toEqual(['/acme/decisions', 'Which r2?'])
  })

  it('opens the newest one that sync delivers over a cached list', async () => {
    useReplica.setState({ caughtUp: false })
    await mount('/acme/decisions')
    expect(title()).toBe('Which r2?')
    await act(async () => ask(['r1', 1], ['r2', 2], ['r3', 3]))
    expect(title()).toBe('Which r3?')
  })

  it('answers the request on screen and opens the next older one, not the newest', async () => {
    await mount('/acme/decisions')
    await act(async () => ask(['r1', 1], ['r2', 2], ['r3', 3]))
    await answer()
    expect([at, title()]).toEqual(['/acme/decisions/r1', 'Which r1?'])
  })
})

describe('a group of requests with room for one column', () => {
  beforeEach(() => {
    room = NARROW
    ask(['r2', 2], ['g1', 1], ['g2', 1])
  })
  const lines = () => host.querySelectorAll('.ag-row').length

  it('opens from the list and goes back to it', async () => {
    await mount('/acme/decisions')
    expect([itemOpen(), lines()]).toEqual([false, 0])
    await press('j')
    expect([itemOpen(), lines()]).toEqual([true, 2])
    await click(barBack())
    expect(itemOpen()).toBe(false)
  })

  it('steps through its lines with J and K, and on to the next item past the last', async () => {
    await mount('/acme/decisions/g1')
    await press('j')
    expect(host.querySelector('.ag-row.on')?.getAttribute('data-ag')).toBe('g2')
    await press('j')
    expect(at).toBe('/acme/decisions/r2')
    await press('k')
    expect(lines()).toBe(2)
  })

  it('opens the next item once every line is answered, and Undo brings the group back', async () => {
    vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [] } as never)
    await mount('/acme/decisions/g1')
    await answer()
    await answer()
    expect([title(), !!receipt()]).toEqual(['Which r2?', true])
    await undo()
    expect(lines()).toBe(2)
  })

  it('shows the receipt on the empty inbox when it was the last item', async () => {
    ask(['g1', 1], ['g2', 1])
    await mount('/acme/decisions/g1')
    await answer()
    await answer()
    expect([itemOpen(), !!receipt(), detail().querySelector('h2')?.textContent]).toEqual([true, true, 'All clear'])
  })
})

describe('Mentions with room for one column', () => {
  it('shows the list, then an open issue with an arrow back', async () => {
    room = NARROW
    await mount('/acme/inbox')
    expect([oneColumn(), itemOpen()]).toEqual([true, false])
    await press('j')
    expect([at, itemOpen()]).toEqual(['/acme/inbox/ACM-1', true])
    await press('j')
    expect(at).toBe('/acme/inbox/ACM-2')
    await press('k')
    expect(at).toBe('/acme/inbox/ACM-1')
    await click(barBack())
    expect([at, itemOpen()]).toEqual(['/acme/inbox', false])
  })

  it('returns to the list on Escape', async () => {
    room = NARROW
    await mount('/acme/inbox/ACM-1')
    await press('Escape')
    expect(at).toBe('/acme/inbox')
  })

  it('keeps the open issue while the room changes', async () => {
    await mount('/acme/inbox/ACM-2')
    expect([oneColumn(), barBack()]).toEqual([false, null])
    await resize(NARROW)
    expect([at, itemOpen(), !!barBack()]).toEqual(['/acme/inbox/ACM-2', true, true])
    // The project filter goes with the list: the key gets its room.
    expect(bar.querySelector('.scope-crumb')).toBeNull()
    await resize(WIDE)
    expect(bar.querySelector('.scope-crumb')).not.toBeNull()
    expect([at, oneColumn()]).toEqual(['/acme/inbox/ACM-2', false])
  })

  it('leaves a phone as it was', async () => {
    window.innerWidth = PHONE_WINDOW
    await mount('/acme/inbox/ACM-1')
    expect(oneColumn()).toBe(false)
    expect(host.querySelectorAll('[aria-label="Back"]')).toHaveLength(1)
  })

  it('brings the list back to where it was scrolled', async () => {
    room = NARROW
    await mount('/acme/inbox')
    const list = () => host.querySelector<HTMLElement>('.ib-list')!
    list().scrollTop = 120
    list().dispatchEvent(new Event('scroll'))
    await press('j')
    // A list that is not shown has no scroll position to keep.
    list().scrollTop = 0
    await press('Escape')
    expect(list().scrollTop).toBe(120)
  })
})

describe('the keys that move through the list', () => {
  const type = (key: string, init: KeyboardEventInit = {}, on: Element = document.body) =>
    act(async () => void on.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init })))

  it('include the arrows', async () => {
    await mount('/acme/decisions/r2')
    await type('ArrowDown')
    expect(at).toBe('/acme/decisions/r1')
    await type('ArrowUp')
    expect(at).toBe('/acme/decisions/r2')
  })

  it('are left alone with a modifier, held down, while typing or under the viewer', async () => {
    await mount('/acme/decisions/r1')
    for (const modifier of ['metaKey', 'ctrlKey', 'altKey', 'repeat'] as const) await type('j', { [modifier]: true })
    await type('j', {}, host.appendChild(document.createElement('input')))
    const viewer = host.appendChild(document.createElement('div'))
    viewer.className = 'rq-viewer'
    await type('j')
    expect(at).toBe('/acme/decisions/r1')
  })

  it('do nothing with nothing to move through', async () => {
    ask()
    await mount('/acme/decisions')
    await type('j')
    expect(at).toBe('/acme/decisions')
  })
})
