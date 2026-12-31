import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import type { Workspace } from '../api'
import { useActivities, type AgentActivity } from '../replica/agentActivity'
import * as idb from '../replica/idb'
import { startReplica, stopReplica, useReplica } from '../replica/store'
import type { Issue, Snapshot } from '../replica/types'
import { openWorkspace, useWorkspaces } from '../shell/workspaces'
import { ActivityLine, ActivityMark } from './AgentActivity'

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
  issues: [{ key: 'APP-1', project_id: 'p1', title: 'Paint', status: 'in_progress', assignee_id: 'forge' }],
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

/** The words on the card or row, and those in the open issue. */
function shown(change: Partial<Issue> = {}) {
  // A static render reads each store's initial state.
  Object.assign(useActivities.getInitialState(), useActivities.getState())
  Object.assign(useReplica.getInitialState(), useReplica.getState())
  const issue = { ...useReplica.getState().view.issues['APP-1']!, ...change }
  const words = (html: string) => html.replace(/(<[^>]*>\s*)+/g, '|')
  return [<ActivityMark issue={issue} />, <ActivityLine issue={issue} />].map((e) => words(renderToStaticMarkup(e)))
}
const NOTHING = ['', '']

it('shows what the stream says the agent does, for how long, and why', () => {
  expect(followed).toBe('/api/sync?after=5&activity=1')
  expect(shown()).toEqual(NOTHING)
  says(working)
  expect(shown()).toEqual(['|Working|', '|Forge is working now|4m|'])
  says({ ...working, state: 'queued', since: 4 * MINUTE, reason: 'Project limit: 2 sessions at once' })
  expect(shown()).toEqual(['|Queued|', '|Queued|now|Project limit: 2 sessions at once|'])
  says()
  expect(shown()).toEqual(NOTHING)
})

it('goes by itself when it runs out, and at once when the issue is closed or gets another assignee', () => {
  says(working)
  expect(shown({ status: 'done' })).toEqual(NOTHING)
  expect(shown({ assignee_id: 'ada' })).toEqual(NOTHING)
  now = 10 * MINUTE - 1
  expect(shown()[0]).toBe('|Working|')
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
