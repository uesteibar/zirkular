import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member, type Workspace } from './api'
import { recurrenceWrite } from './editor/useTextField'
import { createIssue, createLabelAndAdd } from './replica/actions'
import { addSubIssue, useCloseAsk } from './replica/linkActions'
import { createRecurrence, updateRecurrence } from './replica/recurrenceActions'
import { applyEvents } from './replica/reducer'
import { startReplica, stopReplica, useReplica } from './replica/store'
import { EMPTY_REPLICA, type LogEvent, type Recurrence, type Replica } from './replica/types'
import { askWaitingNote, useWaitingAsk } from './replica/waiting'
import { useSession } from './session'
import { createEpicFor, openNewEpic, useEpicUi } from './shell/epics'
import { leave } from './shell/WorkspaceGate'
import { setCurrentWorkspace } from './shell/workspace'
import { applyRepeat } from './ui/RepeatPicker'
import { createPreviewer } from './ui/repeat'
import { resetToasts } from './ui/toast'
import { lastToast } from './ui/toast.testkit'
import { useWorkspaces } from './shell/workspaces'

/** Both workspaces hold an ACME-1: keys repeat. */
const issue = (title: string): LogEvent => ({
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ACME-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title, description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
})

const recurrence = { id: 'r1', project_id: 'p1', text: 'every day', tz: 'UTC', template: { title: 'Water', description: '', labels: [] } } as unknown as Recurrence

type Call = { method: string; url: string; body: Record<string, unknown> | undefined; reply: (r: Response) => void }
/** Every request sent, and the ones not answered yet. */
let sent: Call[] = []
let pending: Call[] = []

const ok = (body: object = { events: [] }) => new Response(JSON.stringify(body), { status: 200 })
const refused = () => new Response(JSON.stringify({ error: { code: 'conflict', message: 'Someone else changed it' } }), { status: 409 })

const settle = () => vi.advanceTimersByTimeAsync(0)

async function answer(body?: object | Response) {
  pending.shift()!.reply(body instanceof Response ? body : ok(body))
  await settle()
}

const lines = () => sent.map((c) => `${c.method} ${c.url}`)
const toast = lastToast

function open(events: LogEvent[], more: Partial<Replica> = {}) {
  const base = { ...applyEvents(EMPTY_REPLICA, events), ...more }
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
}

/** The workspace is left and the next one opens, with an issue of its own under the same key. */
function switchWorkspace(labels: string[] = []) {
  setCurrentWorkspace('')
  setCurrentWorkspace('work')
  open([issue('Other')], { labels })
}

const other = () => useReplica.getState().view.issues['ACME-1']!

const picker = () => {
  const previewer = createPreviewer((body, signal) => api.previewRecurrence(body, signal), () => {})
  previewer.type('every monday', null)
  return previewer
}
const read = { rule: 'FREQ=WEEKLY', rule_kind: 'rrule', sentence: 'Every Monday', tz: 'UTC', next: [] }
const made = { recurrence: { id: 'r2', sentence: 'Every Monday' } }

describe('the later requests of an action whose workspace was left', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    sent = []
    pending = []
    vi.stubGlobal(
      'fetch',
      vi.fn(
        (url: string, init: RequestInit = {}) =>
          new Promise<Response>((reply, fail) => {
            const call = { method: init.method ?? 'GET', url, body: init.body ? JSON.parse(init.body as string) : undefined, reply }
            sent.push(call)
            pending.push(call)
            init.signal?.addEventListener('abort', () => {
              pending = pending.filter((c) => c !== call)
              fail(new DOMException('aborted', 'AbortError'))
            })
          }),
      ),
    )
    open([issue('First')], { recurrences: { r1: recurrence } })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
    setCurrentWorkspace('home')
  })
  afterEach(() => {
    vi.runOnlyPendingTimers()
    useWaitingAsk.setState({ ask: null })
    useCloseAsk.setState({ ask: null })
    useEpicUi.setState({ creating: null, deleting: null, editing: null })
    setCurrentWorkspace('')
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('makes every label and the issue where the create started, whatever labels the other workspace has', async () => {
    const done = createIssue({ project_id: 'p1', title: 'New', labels: ['one', 'two'] })
    switchWorkspace(['two'])
    await answer()
    await answer()
    await answer({ issue: { key: 'ACME-2' }, events: [] })
    expect(await done).toBe('ACME-2')
    expect(lines()).toEqual(['POST /api/labels?workspace=home', 'POST /api/labels?workspace=home', 'POST /api/issues?workspace=home'])
  })

  it('does not say the text is still there for a create whose dialog left with its workspace', async () => {
    void createIssue({ project_id: 'p1', title: 'New' })
    switchWorkspace()
    await settle()
    await answer(new Response(null, { status: 503 }))
    expect(toast()?.message).toBe("Could not create the issue. You're offline")

    setCurrentWorkspace('home')
    void createRecurrence('p1', { text: 'every day', title: 'Water' })
    switchWorkspace()
    await settle()
    await answer(new Response(null, { status: 503 }))
    expect(toast()?.message).toBe("Could not create the recurring issue. You're offline")
  })

  it('follows a new slug of the workspace that was left', async () => {
    useWorkspaces.setState({ list: [{ id: 'w1', slug: 'house' } as Workspace], former: { home: 'w1' } })
    void createIssue({ project_id: 'p1', title: 'New', labels: ['one'] })
    switchWorkspace()
    await answer()
    expect(lines()[1]).toBe('POST /api/issues?workspace=house')
    useWorkspaces.setState({ list: [], former: {} })
  })

  it('makes the labels of a new recurrence there, and does not wait for a replica that will not show it', async () => {
    let result: unknown
    void createRecurrence('p1', { text: 'every day', title: 'Water', labels: ['one'] }).then((r) => (result = r))
    switchWorkspace()
    await answer()
    await answer(made)
    expect(lines()).toEqual(['POST /api/labels?workspace=home', 'POST /api/projects/p1/recurrences?workspace=home'])
    expect(result).toEqual(made.recurrence)
  })

  it('sends the change of a recurrence after its labels', async () => {
    void updateRecurrence('r1', { labels: ['one'] })
    switchWorkspace()
    await answer()
    expect(lines()).toEqual(['POST /api/labels?workspace=home', 'PATCH /api/recurrences/r1'])
    await answer(made)
  })

  // Keys repeat: without the workspace the server cannot tell which issue `from_issue` names, and refuses.
  it('says which workspace the issue that starts to repeat is in', () => {
    void createRecurrence('p1', { text: 'every day', title: 'First', from_issue: 'ACME-1' })
    return settle().then(() => expect(lines()).toEqual(['POST /api/projects/p1/recurrences?workspace=home']))
  })

  it('adds a new label to the issue it was made on, not to the one with the same key', async () => {
    void createLabelAndAdd('ACME-1', 'one')
    switchWorkspace()
    await answer()
    expect(lines()[1]).toBe('PATCH /api/issues/ACME-1?workspace=home')
    expect(sent[1]!.body).toEqual({ add_labels: ['one'] })
    expect(other().labels).toEqual([])
    await answer()
    expect(toast()).toBeNull()
  })

  it('says that the follow-up write was lost, with nothing to press', async () => {
    void createLabelAndAdd('ACME-1', 'one')
    switchWorkspace()
    await answer()
    await answer(refused())
    expect(toast()?.message).toBe('Someone else changed it')
    expect(toast()?.undo).toBeUndefined()
  })

  it('takes a new slug for the workspace on screen for the same workspace', async () => {
    void createLabelAndAdd('ACME-1', 'one')
    setCurrentWorkspace('house')
    await answer()
    expect(lines()[1]).toBe('PATCH /api/issues/ACME-1?workspace=house')
    expect(other().labels).toEqual(['one'])
  })

  it('still sends the follow-up after a switch away and back, while the replica is empty', async () => {
    void createLabelAndAdd('ACME-1', 'one')
    setCurrentWorkspace('')
    setCurrentWorkspace('home')
    open([])
    await answer()
    expect(lines()[1]).toBe('PATCH /api/issues/ACME-1?workspace=home')
  })

  it('links the sub-issue to its parent there', async () => {
    void addSubIssue('ACME-1', 'Sub')
    await settle()
    switchWorkspace()
    await answer({ issue: { key: 'ACME-2' }, events: [] })
    expect(lines()[1]).toBe('PATCH /api/issues/ACME-2?workspace=home')
    expect(sent[1]!.body).toEqual({ add_links: [{ relation: 'parent', key: 'ACME-1' }] })
    expect(useReplica.getState().view.links).toEqual([])
    await answer()
    expect(toast()).toBeNull()
  })

  it('puts the issue into its new epic there, and says nothing', async () => {
    void createEpicFor('p1', 'Garden', '', 'ACME-1')
    switchWorkspace()
    await answer({ epic: { id: 'e1' }, events: [] })
    expect(lines()[1]).toBe('PATCH /api/issues/ACME-1?workspace=home')
    expect(other().epic_id).toBeNull()
    await answer()
    expect(toast()).toBeNull()
  })

  it('makes an issue repeat when the switch comes while the rule is being read', async () => {
    const previewer = picker()
    void applyRepeat({ kind: 'issue', key: 'ACME-1' }, { issue: useReplica.getState().view.issues['ACME-1'] }, previewer)
    switchWorkspace()
    // The picker goes with its workspace, and stops its reader.
    previewer.stop()
    await settle()
    while (pending[0]?.url.endsWith('/preview')) await answer(read)
    expect(pending[0]?.url).toBe('/api/projects/p1/recurrences?workspace=home')
    expect(pending[0]?.body).toMatchObject({ text: 'every monday', from_issue: 'ACME-1' })
    await answer(made)
    await vi.advanceTimersByTimeAsync(10_000)
    expect(toast()).toBeNull()
  })

  it('changes a recurrence that the screen no longer holds', async () => {
    void applyRepeat({ kind: 'recurrence', id: 'r1' }, { rec: recurrence }, picker())
    switchWorkspace()
    await answer(read)
    while (pending[0]?.url.endsWith('/preview')) await answer(read)
    expect(pending[0]?.url).toBe('/api/recurrences/r1')
    expect(pending[0]?.body).toEqual({ text: 'every monday' })
    await answer(made)
    expect(toast()).toBeNull()
  })

  it('saves what was typed into a recurrence after it was left', async () => {
    vi.stubGlobal('EventSource', class { close() {} addEventListener() {} })
    useWorkspaces.setState({ list: [{ id: 'w-home', slug: 'home' } as Workspace], former: {} })
    const started = startReplica('u1', 'w-home', () => {})
    await settle()
    await answer({ seq: 1, members: [], projects: [], epics: [], labels: [], issues: [], recurrences: [recurrence] })
    await started
    const write = recurrenceWrite('r1', 'title')
    stopReplica()
    switchWorkspace()
    const saved = write('Water the plants', { keepalive: false })
    await settle()
    expect(lines().slice(1)).toEqual(['PATCH /api/recurrences/r1'])
    expect(sent[1]!.body).toEqual({ title: 'Water the plants' })
    await answer(made)
    await expect(saved).resolves.toBeUndefined()
    useWorkspaces.setState({ list: [] })
  })

  it('takes no prompt and no dialog along to the next workspace', () => {
    askWaitingNote({ key: 'ACME-1', send: async () => true })
    useCloseAsk.setState({ ask: {} as NonNullable<ReturnType<typeof useCloseAsk.getState>['ask']> })
    openNewEpic({ projectId: 'p1', assignKey: 'ACME-1' } as Parameters<typeof openNewEpic>[0])
    leave()
    expect(useWaitingAsk.getState().ask).toBeNull()
    expect(useCloseAsk.getState().ask).toBeNull()
    expect(useEpicUi.getState()).toMatchObject({ creating: null, deleting: null, editing: null })
  })
})
