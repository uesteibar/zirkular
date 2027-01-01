import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import type { Workspace } from '../api'
import { useActivities, type AgentActivity } from '../replica/agentActivity'
import * as idb from '../replica/idb'
import { startReplica, stopReplica, useReplica } from '../replica/store'
import type { Issue, Snapshot } from '../replica/types'
import { openWorkspace, useWorkspaces } from '../shell/workspaces'
import { ActivityLine } from './AgentActivity'
import { KCard } from './board/Board'

let now = 0
vi.mock('../ui/time', async (original) => ({ ...(await original<object>()), useNow: () => now }))

const MINUTE = 60_000
const home: Workspace = { id: 'w-home', slug: 'home', name: 'Home', role: 'owner', owners: ['ada'] }
const forge = { id: 'forge', name: 'Forge', short: 'Forge', kind: 'agent', revoked_at: null }
const snapshot = {
  seq: 5,
  members: [forge],
  projects: [],
  epics: [],
  labels: [],
  issues: [{ key: 'APP-1', project_id: 'p1', title: 'Paint', status: 'in_progress', assignee_id: 'forge', labels: [], pull_requests: [] }],
} as unknown as Snapshot
const working: AgentActivity = { project_id: 'p1', issue_key: 'APP-1', member: 'forge', state: 'working', since: 0, expires_at: 10 * MINUTE }

/** The stream of the server: `says` is one message with what agents do. */
let says: (...activities: AgentActivity[]) => void
let followed = ''

beforeEach(async () => {
  now = 4 * MINUTE
  vi.stubGlobal(
    'EventSource',
    class {
      constructor(url: string) {
        followed = url
      }
      addEventListener(kind: string, heard: (m: { data: string }) => void) {
        if (kind === 'activity') says = (...activities) => heard({ data: JSON.stringify({ activities }) })
      }
      close() {}
    },
  )
  vi.stubGlobal('fetch', async () => new Response(JSON.stringify(snapshot), { status: 200 }))
  useWorkspaces.setState({ list: [home], open: null, former: {} })
  openWorkspace(home)
  await startReplica('ada', home.id, () => {})
})
afterEach(() => {
  stopReplica()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

/** What a board card says and draws of it, and the words in the open issue. */
function shown(change: Partial<Issue> = {}) {
  // A static render reads each store's initial state.
  Object.assign(useActivities.getInitialState(), useActivities.getState())
  Object.assign(useReplica.getInitialState(), useReplica.getState())
  const issue = { ...useReplica.getState().view.issues['APP-1']!, ...change }
  const card = renderToStaticMarkup(
    <MemoryRouter>
      <KCard issue={issue} hideEpic />
    </MemoryRouter>,
  )
  const line = renderToStaticMarkup(<ActivityLine issue={issue} />).replace(/(<[^>]*>\s*)+/g, '|')
  return {
    label: /aria-label="([^"]*)" data-tip="[^"]*" data-menu="assignee"/.exec(card)?.[1] ?? null,
    badge: /av-badge (\w+)/.exec(card)?.[1] ?? null,
    meta: card.includes('k-meta'),
    line,
  }
}
const NOTHING = { label: null, badge: null, meta: false, line: '' }

it('shows what the stream says the agent does, for how long, and why', () => {
  expect(followed).toBe('/api/sync?after=5&activity=1')
  expect(shown()).toEqual(NOTHING)
  says(working)
  expect(shown()).toEqual({ label: 'Assignee: Forge · working for 4m · not claimed. Change', badge: 'working', meta: false, line: '|Forge is working now|4m|' })
  says({ ...working, state: 'queued', since: 4 * MINUTE, reason: 'Project limit: 2 sessions at once' })
  expect(shown()).toEqual({
    label: 'Assignee: Forge · queued now · Project limit: 2 sessions at once · not claimed. Change',
    badge: 'queued',
    meta: false,
    line: '|Queued|now|Project limit: 2 sessions at once|',
  })
  says()
  expect(shown()).toEqual(NOTHING)
})

it('goes by itself when it runs out, and at once when the issue is closed or gets another assignee', () => {
  says(working)
  expect(shown({ status: 'done' })).toEqual(NOTHING)
  expect(shown({ assignee_id: 'ada' })).toEqual(NOTHING)
  now = 10 * MINUTE - 1
  expect(shown().badge).toBe('working')
  now = 10 * MINUTE
  expect(shown()).toEqual(NOTHING)
})

it('is not taken for that of the same key in another workspace', () => {
  says({ ...working, project_id: 'p-lab' })
  expect(shown()).toEqual(NOTHING)
})

it('neither moves the cursor nor is kept on this device, and leaving the workspace forgets it', () => {
  const saved = vi.spyOn(idb, 'saveCache')
  says(working)
  expect(useReplica.getState().base.seq).toBe(5)
  stopReplica()
  expect(JSON.stringify(saved.mock.calls)).toContain('APP-1')
  expect(JSON.stringify(saved.mock.calls)).not.toContain('expires_at')
  expect(useActivities.getState().all).toEqual([])
})
