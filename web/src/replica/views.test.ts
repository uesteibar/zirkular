import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { useWorkspaces } from '../shell/workspaces'
import { BUILD_ID } from './idb'
import { memoryIndexedDB } from './memoryIdb.testkit'
import { applyEvents, fromSnapshot } from './reducer'
import { projectViews } from './select'
import { receiveEvents, startReplica, stopReplica, useReplica } from './store'
import { EMPTY_REPLICA, type LogEvent, type Replica, type Snapshot, type View } from './types'
import { deleteView, duplicateView, moveView, updateView } from './viewActions'

const display: View['display'] = { layout: 'list', group: 'none', daily_group: 'status', done: false, canceled: false, sub_issues: true }
const view = (id: string, rank: string, more: Partial<View> = {}): View => ({ id, project_id: 'p1', name: id, filters: [], display, rank, maker_id: 'u1', created_at: 1, ...more })

let seq = 0
const event = (kind: string, payload: object, actor = 'u1'): LogEvent => ({ seq: ++seq, at: seq, actor, kind, issue_key: null, payload })
const project: LogEvent = { seq: 1, at: 1, actor: 'u1', kind: 'project.created', issue_key: null, payload: { id: 'p1', key: 'OPS', name: 'Ops' } }

const names = (r: Replica = useReplica.getState().view) => projectViews(r, 'p1').map((v) => v.id)
const one = (id: string) => useReplica.getState().view.views[id]!

function open(...events: LogEvent[]) {
  const base = applyEvents(EMPTY_REPLICA, [project, ...events])
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
}

beforeEach(() => {
  seq = project.seq
  useSession.setState({ member: { id: 'u1' } as Member })
  resetToasts()
})
afterEach(() => vi.restoreAllMocks())

describe('the views of the replica', () => {
  it('come in the order of their rank, and only those of the project', () => {
    open(event('view.created', view('late', 'k')), event('view.created', view('early', 'V')), event('view.created', view('other', 'A', { project_id: 'p2' })))
    expect(names()).toEqual(['early', 'late'])
  })

  it('take each thing an update changed, and keep the rest', () => {
    const filters = [{ field: 'label', op: 'is', values: ['bug'] }]
    open(event('view.created', view('v1', 'V')), event('view.updated', { id: 'v1', name: { from: 'v1', to: 'Bugs' }, filters: { from: [], to: filters } }))
    expect(one('v1')).toEqual({ ...view('v1', 'V'), name: 'Bugs', filters })
    receiveEvents([event('view.updated', { id: 'v1', display: { from: display, to: { ...display, layout: 'board' } }, rank: { from: 'V', to: 'k' } })])
    expect(one('v1')).toMatchObject({ name: 'Bugs', display: { layout: 'board', group: 'none' }, rank: 'k' })
  })

  it('go and come back as they were', () => {
    const made = view('v1', 'V')
    open(event('view.created', made), event('view.deleted', made))
    expect(names()).toEqual([])
    receiveEvents([event('view.restored', { ...made, rank: 'k' })])
    expect(one('v1').rank).toBe('k')
  })

  it('go with their project and come back with it', () => {
    const made = view('v1', 'V')
    open(event('view.created', made))
    const was = useReplica.getState().view.projects.p1
    receiveEvents([event('project.deleted', { id: 'p1' })])
    expect(names()).toEqual([])
    receiveEvents([event('project.restored', { id: 'p1', project: was, epics: [], issues: [], views: [made] })])
    expect(names()).toEqual(['v1'])
    // Restored from a delete that was logged before views.
    receiveEvents([event('project.deleted', { id: 'p1' }), event('project.restored', { id: 'p1', project: was, epics: [], issues: [] })])
    expect(names()).toEqual([])
  })
})

const snapshot = (more: Partial<Snapshot> = {}): Snapshot => ({ seq: 5, members: [], projects: [], epics: [], labels: [], issues: [], ...more })

describe('a server or a cache from before views', () => {
  it('has none, from a snapshot that does not say', () => {
    expect(fromSnapshot(snapshot()).views).toEqual({})
    expect(names(fromSnapshot(snapshot()))).toEqual([])
  })

  it('a cache of an older build is left for a fresh snapshot, which brings the views', async () => {
    const { kv, indexedDB } = memoryIndexedDB()
    vi.stubGlobal('indexedDB', indexedDB)
    vi.stubGlobal('EventSource', class { close() {} addEventListener() {} })
    useWorkspaces.setState({ list: [], open: null } as never)
    const { views: _none, ...before } = EMPTY_REPLICA
    kv.set('replica:w1', { owner: 'u1', workspace: 'w1', build: 'the-build-before-views', replica: { ...before, seq: 5 } })
    const read = vi.spyOn(api, 'snapshot').mockResolvedValue(snapshot({ views: [view('v1', 'V')] }))
    await startReplica('u1', 'w1', () => {})
    expect(read).toHaveBeenCalledOnce()
    expect(names()).toEqual(['v1'])
    // What is saved now is of this build.
    await vi.waitFor(() => expect(kv.get('replica:w1')).toMatchObject({ build: BUILD_ID, replica: { views: { v1: { id: 'v1' } } } }), { timeout: 3_000 })
    stopReplica()
    vi.unstubAllGlobals()
  })
})

describe('writes on a view', () => {
  beforeEach(() => open(event('view.created', view('v1', 'F')), event('view.created', view('v2', 'V')), event('view.created', view('v3', 'k'))))

  it('show at once, send only what they carry, and go back when refused', async () => {
    let refuse!: (e: unknown) => void
    const send = vi.spyOn(api, 'updateView').mockReturnValue(new Promise((_, no) => (refuse = no)))
    const sent = updateView('v1', { display: { layout: 'board' } })
    expect(one('v1').display).toEqual({ ...display, layout: 'board' })
    expect(send).toHaveBeenCalledWith('v1', { display: { layout: 'board' } })
    refuse(new ApiError(400, 'invalid', 'No such layout'))
    expect(await sent).toBe(false)
    expect(one('v1').display).toEqual(display)
    expect(lastToast()).toMatchObject({ message: 'No such layout', icon: 'x' })
  })

  it.each([
    ['left', 'v2', -1, { before: 'v1' }, ['v2', 'v1', 'v3']],
    ['right', 'v2', 1, { after: 'v3' }, ['v1', 'v3', 'v2']],
  ] as const)('moves one place to the %s', async (_, id, by, body, order) => {
    const send = vi.spyOn(api, 'updateView').mockResolvedValue({ events: [] })
    const sent = moveView(id, by)
    expect(names()).toEqual(order)
    await sent
    expect(send).toHaveBeenCalledWith(id, body)
  })

  it('does not move past the ends', () => {
    const send = vi.spyOn(api, 'updateView')
    void moveView('v1', -1)
    void moveView('v3', 1)
    expect(send).not.toHaveBeenCalled()
  })

  it('are deleted at once, and Undo is a real restore', async () => {
    const send = vi.spyOn(api, 'deleteView').mockResolvedValue(undefined)
    const back = vi.spyOn(api, 'restoreView').mockResolvedValue({ events: [] })
    const pending = deleteView('v2')!
    expect(names()).toEqual(['v1', 'v3'])
    await pending.sent
    void pending.undo()
    expect(names()).toEqual(['v1', 'v2', 'v3'])
    expect(one('v2')).toEqual(view('v2', 'V'))
    await vi.waitFor(() => expect(back).toHaveBeenCalledWith('v2'))
    expect(send).toHaveBeenCalledOnce()
  })
})

describe('Duplicate', () => {
  const filters: View['filters'] = [{ field: 'status', op: 'is_not', values: ['done'] }]
  const copy = (name: string) => view('v9', 'z', { name, filters })

  it('makes a copy of what is saved, right after the view', async () => {
    open(event('view.created', view('v1', 'F', { name: 'Mine', filters })), event('view.created', view('v2', 'V')))
    const make = vi.spyOn(api, 'createView').mockImplementation(async (_, body) => ({ view: copy(body.name), events: [event('view.created', copy(body.name))] }))
    const move = vi.spyOn(api, 'updateView').mockImplementation(async () => ({ events: [event('view.updated', { id: 'v9', rank: { from: 'z', to: 'K' } })] }))
    expect(await duplicateView('v1')).toBe('v9')
    expect(make.mock.calls[0]!.slice(0, 2)).toEqual(['p1', { name: 'Mine copy', filters, display }])
    expect(move).toHaveBeenCalledWith('v9', { after: 'v1' })
    expect(names()).toEqual(['v1', 'v9', 'v2'])
  })

  it('cuts the name to what the server takes', async () => {
    open(event('view.created', view('v1', 'F', { name: 'n'.repeat(78), filters })))
    const make = vi.spyOn(api, 'createView').mockImplementation(async (_, body) => ({ view: copy(body.name), events: [event('view.created', copy(body.name))] }))
    vi.spyOn(api, 'updateView').mockResolvedValue({ events: [] })
    await duplicateView('v1')
    expect(make.mock.calls[0]![1].name).toBe(`${'n'.repeat(78)} c`)
  })
})
