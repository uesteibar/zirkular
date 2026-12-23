import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import type { Member } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type AgentRequest, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { IssueLine } from './decision/issueLine'
import { Issue } from './Issue'

// No window here: a desktop screen and a still clock stand in for what reads it.
vi.mock('../ui/state', async (original) => ({ ...(await original<object>()), isMobile: () => false, usePhone: () => false }))
// The rail's pull requests watch the screen's width, which a static render cannot.
vi.mock('./pullRequests/PullRequests', () => ({ PullRequestsRail: () => null, openPasteRow: () => {} }))
vi.mock('../ui/time', async (original) => ({ ...(await original<object>()), useNow: () => 3_000 }))

const MAKER = 'u1'
const MAKER_NAME = 'Robin'
const BY_RECURRENCE = 'Created by a recurrence'

const event = (seq: number, kind: string, payload: object): LogEvent => ({ seq, at: seq * 1_000, actor: MAKER, kind, issue_key: 'ZIR-1', payload })
const created = (more: object) =>
  event(2, 'issue.created', { project_id: 'p1', number: 1, epic_id: null, title: 'Water the plants', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V', ...more })

/** A static render reads each store's initial state, so what the test set goes there. */
function load(more: object) {
  const base = applyEvents(EMPTY_REPLICA, [
    event(1, 'project.created', { id: 'p1', name: 'Home', key: 'ZIR', icon: 'box' }),
    created(more),
  ])
  const member = { id: MAKER, name: MAKER_NAME, short: MAKER_NAME, kind: 'human', avatar: '' } as unknown as Member
  const view = { ...base, members: { [MAKER]: member } as typeof base.members }
  useReplica.setState({ base: view, view, overlays: [], phase: 'ready', live: true, caughtUp: true })
  useSession.setState({ member })
  Object.assign(useReplica.getInitialState(), useReplica.getState())
  Object.assign(useSession.getInitialState(), useSession.getState())
}

/** The first line of the Activity, as it shows. */
function activityLine() {
  const html = renderToStaticMarkup(
    <MemoryRouter initialEntries={['/issues/ZIR-1']}>
      <Routes>
        <Route path="/issues/:key" element={<Issue />} />
      </Routes>
    </MemoryRouter>,
  )
  const from = html.indexOf('<div class="ev">')
  return html.slice(from, html.indexOf('</div>', html.indexOf('class="t"', from)))
}

const decisionFacts = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <IssueLine r={{ id: 'r1', issue_key: 'ZIR-1' } as AgentRequest} />
    </MemoryRouter>,
  )

const textOf = (html: string) => html.replace(/<[^>]*>/g, '')

describe('the creation of a recurring copy', () => {
  it('is nobody’s on the issue: no name, no avatar, no member link', () => {
    load({ recurrence_id: 'rc1' })
    const line = activityLine()
    expect(textOf(line)).toContain(BY_RECURRENCE)
    expect(textOf(line)).not.toContain(MAKER_NAME)
    expect(line).not.toContain('href=')
    expect(line).not.toContain('class="av')
  })

  it('leaves any other creation to its maker', () => {
    load({})
    const line = activityLine()
    expect(textOf(line)).toContain(`${MAKER_NAME} created the issue`)
    expect(line).toContain('href=')
  })

  it('is nobody’s in a decision’s issue facts too', () => {
    load({ recurrence_id: 'rc1' })
    const html = decisionFacts()
    expect(textOf(html)).toContain(BY_RECURRENCE)
    expect(textOf(html)).not.toContain(MAKER_NAME)
  })
})
