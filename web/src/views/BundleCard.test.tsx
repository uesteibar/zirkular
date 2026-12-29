// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { BundleCard, OPEN_LINE } from './BundleCard'
import { REVEAL_MS } from './inboxGroup/Agenda'

const ME = 'u1'
const created: LogEvent = {
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ZIR-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
}
const asked = (seq: number, id: string): LogEvent => ({
  seq,
  at: 2_000 + seq,
  actor: 'a1',
  kind: 'request.created',
  issue_key: 'ZIR-1',
  payload: { id, to: ME, title: `Ask ${id}?`, blocks: [{ type: 'approval', id: 'ok' }] },
})

let root: Root
let host: HTMLElement
/** Every element scrolled into view, in order. jsdom has no layout, so the scroll is recorded, not made. */
let scrolled: Element[]

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  const base = applyEvents(EMPTY_REPLICA, [created, asked(2, 'r1'), asked(3, 'r2')])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: ME } as Member })
  scrolled = []
  Element.prototype.scrollIntoView = function (this: Element) {
    scrolled.push(this)
  }
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

async function render() {
  await act(async () =>
    root.render(
      <MemoryRouter>
        <BundleCard ids={['r1', 'r2']} me={ME} />
      </MemoryRouter>,
    ),
  )
}

/** A jump to a request's line, as the Answer on the banner sends it, then the time the line takes to open and scroll. */
async function jumpTo(id: string) {
  act(() => {
    host.querySelector(`[data-line="${id}"]`)!.dispatchEvent(new CustomEvent(OPEN_LINE, { bubbles: true, detail: { id } }))
  })
  await new Promise((done) => setTimeout(done, REVEAL_MS + 50))
}

describe('a jump to a request in a bundle', () => {
  it('brings the line into view when it is open already, and again on the next press', async () => {
    await render()
    const line = host.querySelector<HTMLElement>('[data-line="r1"]')!
    expect(line.classList.contains('on')).toBe(true)

    await jumpTo('r1')
    expect(scrolled).toHaveLength(1)
    expect(scrolled[0]).toBe(line)

    scrolled = []
    await jumpTo('r1')
    expect(scrolled).toHaveLength(1)
    expect(scrolled[0]).toBe(line)
  })
})
