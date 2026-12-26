import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { Member } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { Decisions } from './Decisions'

// No window here: a desktop screen and a still clock stand in for what reads it.
vi.mock('../ui/state', async (original) => ({ ...(await original<object>()), isMobile: () => false, usePhone: () => false }))
vi.mock('../ui/time', async (original) => ({ ...(await original<object>()), useNow: () => 3_000 }))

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
  payload: { id, to: 'u1', title: `Which ${id}?`, blocks: [{ type: 'choice', id: 'pick', options: [{ id: 'a', label: 'A' }, { id: 'b', label: 'B' }] }] },
})

/** A static render reads each store's initial state, so what the test set goes there. */
const seed = () => {
  Object.assign(useReplica.getInitialState(), useReplica.getState())
  Object.assign(useSession.getInitialState(), useSession.getState())
}
const at = (url: string) => (
  seed(),
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[url]}>
      <Routes>
        <Route path="/decisions/:id?" element={<Decisions />} />
      </Routes>
    </MemoryRouter>,
  )
)
/** The request ids of the agenda lines that show open. */
const openLines = (html: string) =>
  html
    .split('data-ag="')
    .slice(1)
    .filter((line) => line.slice(0, line.indexOf('</button>')).includes('aria-expanded="true"'))
    .map((line) => line.slice(0, line.indexOf('"')))

function load(ids: string[], caughtUp: boolean) {
  const base = applyEvents(EMPTY_REPLICA, [created, ...ids.map((id, i) => asked(2 + i, id))])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready', live: caughtUp, caughtUp })
}

describe('a link to a request', () => {
  beforeEach(() => useSession.setState({ member: { id: 'u1' } as Member }))

  it('opens its line in the group, not the first unanswered one', () => {
    load(['r1', 'r2', 'r3'], true)
    expect(openLines(at('/decisions/r3'))).toEqual(['r3'])
    expect(openLines(at('/decisions/r2'))).toEqual(['r2'])
  })

  it('says nothing about an id the replica has not caught up to', () => {
    for (const ids of [[], ['r1']]) {
      load(ids, false)
      const html = at('/decisions/r9')
      expect(html).not.toMatch(/All clear|Pick a request|Request not found/)
      expect(html).toContain('aria-busy="true"')
    }
  })

  it('treats an unknown id as before once caught up', () => {
    load([], true)
    expect(at('/decisions/r9')).toContain('Nothing to answer yet')
    load(['r1'], true)
    expect(at('/decisions/r9')).toContain('Pick a request')
  })
})

describe('an inbox with nothing open', () => {
  beforeEach(() => useSession.setState({ member: { id: 'u1' } as Member }))

  const answered: LogEvent = { seq: 3, at: 2_500, actor: 'u1', kind: 'request.answered', issue_key: 'ZIR-1', payload: { id: 'r1', answer: { pick: 'a' } } }
  const inbox = (events: LogEvent[]) => {
    const base = applyEvents(EMPTY_REPLICA, [created, ...events])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready', live: true, caughtUp: true })
    return at('/decisions')
  }

  it('explains what will land here to someone who never had a request', () => {
    const toSomeoneElse = { ...asked(2, 'r1'), payload: { ...(asked(2, 'r1').payload as object), to: 'u2' } }
    for (const html of [inbox([]), inbox([toSomeoneElse])]) {
      expect(html).toContain('Nothing to answer yet')
      expect(html).toContain('When an agent needs you, it asks here.')
      expect(html).not.toContain('All clear')
    }
  })

  it('says all clear to someone who answered everything', () => {
    const html = inbox([asked(2, 'r1'), answered])
    expect(html).toContain('All clear')
    expect(html).toContain('You answered everything.')
  })
})
