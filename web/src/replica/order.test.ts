/** Changes of one issue reach the server in the order they were made. The screen never waits for that (ZIR-293). */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../api'
import { useSession } from '../session'
import { currentWorkspace, setCurrentWorkspace } from '../shell/workspace'
import { answerRequest, deleteIssue, moveIssue, saveText, updateIssue } from './actions'
import { linkIssues } from './linkActions'
import { applyEvents } from './reducer'
import { stopReplica, TURN_LIMIT_MS, useReplica } from './store'
import { EMPTY_REPLICA, type LogEvent, type Status } from './types'

const ME = 'ane'
const event = (seq: number, kind: string, key: string | null, payload: object, actor = ME): LogEvent => ({ seq, at: seq * 1_000, actor, kind, issue_key: key, payload })
const made = (seq: number, number: number) =>
  event(seq, 'issue.created', `ZIR-${number}`, { project_id: 'p1', number, title: `Issue ${number}`, description: '', status: 'todo', labels: [], rank: `V${number}` })
const log = [
  event(1, 'project.created', null, { id: 'p1', key: 'ZIR', name: 'Acme' }),
  made(2, 1),
  made(3, 2),
  made(4, 3),
  event(5, 'request.created', 'ZIR-1', { id: 'q1', to: ME, title: 'Which one?', blocks: [] }, 'scout'),
]

const status = (key = 'ZIR-1') => useReplica.getState().view.issues[key]!.status
const answersSoon = () => new Promise((resolve) => setTimeout(resolve, 0))

/** The writes that went out, in order, and what answers the one the test holds back. */
let sent: string[]
let answer: () => void
let refuse: () => void

/** Every PATCH is noted and accepted; the first one waits for `answer` or `refuse`. */
function slowFirst() {
  let seq = 10
  const accept = (key: string, body: { status?: Status }) => ({ events: [event(seq++, 'issue.updated', key, { status: { from: 'todo', to: body.status } })] })
  vi.spyOn(api, 'updateIssue')
    .mockImplementation(async (key, body) => {
      sent.push(`${key} ${Object.values(body).flat().map((v) => (typeof v === 'object' ? 'link' : v)).join()} @${currentWorkspace()}`)
      return accept(key, body)
    })
    .mockImplementationOnce((key, body) => {
      sent.push(`${key} ${body.status} @${currentWorkspace()}`)
      return new Promise((resolve, reject) => {
        answer = () => resolve(accept(key, body))
        refuse = () => reject(new Error('Not now'))
      })
    })
}

beforeEach(() => {
  sent = []
  setCurrentWorkspace('acme')
  const base = applyEvents(EMPTY_REPLICA, log)
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: ME } as Member })
  slowFirst()
})
afterEach(() => {
  answer()
  stopReplica()
  setCurrentWorkspace('')
  vi.restoreAllMocks()
})

describe('two changes of one issue', () => {
  it('show at once, and the second goes out when the first has its answer', async () => {
    void updateIssue('ZIR-1', { status: 'in_progress' })
    void updateIssue('ZIR-1', { status: 'in_review' })
    await answersSoon()
    expect(status()).toBe('in_review')
    expect(sent).toEqual(['ZIR-1 in_progress @acme'])
    answer()
    await answersSoon()
    expect(sent).toEqual(['ZIR-1 in_progress @acme', 'ZIR-1 in_review @acme'])
    expect(status()).toBe('in_review')
  })

  it('the second goes out when the first is refused', async () => {
    void updateIssue('ZIR-1', { status: 'in_progress' })
    const second = updateIssue('ZIR-1', { status: 'in_review' })
    refuse()
    expect(await second).toBe(true)
    expect(sent.at(-1)).toBe('ZIR-1 in_review @acme')
    expect(status()).toBe('in_review')
  })

  it('a delete waits for the change before it', async () => {
    const remove = vi.spyOn(api, 'deleteIssue').mockResolvedValue()
    void updateIssue('ZIR-1', { status: 'in_progress' })
    deleteIssue('ZIR-1')
    await answersSoon()
    expect(remove).not.toHaveBeenCalled()
    answer()
    await answersSoon()
    expect(remove).toHaveBeenCalledWith('ZIR-1')
  })

  it('the one that waited goes to the workspace it was made in', async () => {
    void updateIssue('ZIR-1', { status: 'in_progress' })
    void updateIssue('ZIR-1', { status: 'in_review' })
    setCurrentWorkspace('home')
    answer()
    await answersSoon()
    expect(sent.at(-1)).toBe('ZIR-1 in_review @acme')
  })
})

describe('a change behind one that gets no answer', () => {
  beforeEach(() => void vi.useFakeTimers())
  afterEach(() => void vi.useRealTimers())
  const later = (ms: number) => vi.advanceTimersByTimeAsync(ms)

  it('waits only so long for it, and the screen stays as it is', async () => {
    void updateIssue('ZIR-1', { title: 'Order the parts' })
    void updateIssue('ZIR-1', { status: 'in_review' })
    await later(TURN_LIMIT_MS - 1)
    expect(sent).toHaveLength(1)
    await later(1)
    expect(sent.slice(1)).toEqual(['ZIR-1 in_review @acme'])
    expect(useReplica.getState().view.issues['ZIR-1']).toMatchObject({ title: 'Order the parts', status: 'in_review' })
  })

  it('goes out before the next one, which waits for its answer', async () => {
    void updateIssue('ZIR-1', { status: 'in_progress' })
    const second = vi.spyOn(api, 'moveIssue').mockImplementation(() => new Promise((resolve) => setTimeout(() => resolve({ events: [] } as never), TURN_LIMIT_MS / 2)))
    void moveIssue('ZIR-1', { status: 'todo', after: 'ZIR-2' })
    void updateIssue('ZIR-1', { status: 'in_review' })
    await later(TURN_LIMIT_MS)
    expect(second).toHaveBeenCalledOnce()
    expect(sent).toHaveLength(1)
    await later(TURN_LIMIT_MS / 2)
    expect(sent.slice(1)).toEqual(['ZIR-1 in_review @acme'])
  })

  it('takes it back all the same: the server may have it', async () => {
    vi.spyOn(api, 'deleteIssue').mockReturnValue(new Promise(() => {}))
    const restore = vi.spyOn(api, 'restoreIssue').mockResolvedValue({ events: [] } as never)
    void deleteIssue('ZIR-1')!.undo()
    await later(TURN_LIMIT_MS)
    expect(restore).toHaveBeenCalledWith('ZIR-1')
    expect(status()).toBe('todo')
  })
})

describe('a change that names another issue', () => {
  it('waits for that one: a card dropped under one that still moves', async () => {
    const move = vi.spyOn(api, 'moveIssue').mockResolvedValue({ events: [] })
    void updateIssue('ZIR-2', { status: 'in_progress' })
    void moveIssue('ZIR-1', { status: 'in_progress', after: 'ZIR-2' })
    await answersSoon()
    expect(status()).toBe('in_progress')
    expect(move).not.toHaveBeenCalled()
    answer()
    await answersSoon()
    expect(move).toHaveBeenCalledWith('ZIR-1', { status: 'in_progress', after: 'ZIR-2' })
  })

  it('has that one wait too: its neighbour leaves only after the drop is in', async () => {
    let dropped!: () => void
    vi.spyOn(api, 'moveIssue').mockReturnValue(new Promise((resolve) => (dropped = () => resolve({ events: [] }))))
    void moveIssue('ZIR-1', { status: 'todo', after: 'ZIR-2' })
    void updateIssue('ZIR-2', { status: 'in_progress' })
    await answersSoon()
    expect(sent).toEqual([])
    dropped()
    await answersSoon()
    expect(sent).toEqual(['ZIR-2 in_progress @acme'])
  })

  it('waits for the other end of a link', async () => {
    void updateIssue('ZIR-2', { status: 'in_progress' })
    void linkIssues('relates', 'ZIR-1', 'ZIR-2')
    await answersSoon()
    expect(useReplica.getState().view.links).toHaveLength(1)
    expect(sent).toHaveLength(1)
    answer()
    await answersSoon()
    expect(sent.at(-1)).toBe('ZIR-1 link @acme')
  })
})

describe('what does not wait', () => {
  it('a change of another issue', async () => {
    void updateIssue('ZIR-1', { status: 'in_progress' })
    void updateIssue('ZIR-2', { status: 'in_review' })
    expect(sent).toEqual(['ZIR-1 in_progress @acme', 'ZIR-2 in_review @acme'])
  })

  it('a text saved as the page closes, which has no later', async () => {
    void updateIssue('ZIR-1', { status: 'in_progress' })
    void saveText('ZIR-1', 'title', 'Order the parts', { keepalive: true })
    expect(sent.at(-1)).toBe('ZIR-1 Order the parts @acme')
  })

  it('a change behind a decision whose answer is on its way', async () => {
    vi.spyOn(api, 'answer').mockReturnValue(new Promise(() => {}))
    answerRequest('q1', { values: {} })
    void updateIssue('ZIR-1', { status: 'in_progress' })
    expect(sent).toEqual(['ZIR-1 in_progress @acme'])
  })
})
