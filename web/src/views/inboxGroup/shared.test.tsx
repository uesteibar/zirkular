// @vitest-environment jsdom
import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../../api'
import { UNDO_WINDOW_MS } from '../../replica/actions'
import { applyEvents } from '../../replica/reducer'
import { useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type AgentRequest, type LogEvent } from '../../replica/types'
import { useSession } from '../../session'
import { takeBack, undoableUntil } from '../inboxReceipt'
import { useAnswers } from './shared'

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
  at: 2_000,
  actor: 'a1',
  kind: 'request.created',
  issue_key: 'ZIR-1',
  payload: { id, to: 'u1', title: `Which ${id}?`, blocks: [{ type: 'choice', id: 'pick', options: [{ id: 'a', label: 'A', recommended: true }, { id: 'b', label: 'B' }] }] },
})
const IDS = ['r1', 'r2', 'r3']
const T0 = 10_000_000

const shown = () => IDS.map((id) => useReplica.getState().view.requests[id]!) as AgentRequest[]

/**
 * The answers of one bundle visit, as the agenda holds them. It renders once; `rerender` hands the hook
 * the requests as they show now, as the agenda's next render would.
 */
function visit() {
  const rs = shown()
  let answers: ReturnType<typeof useAnswers> | null = null
  const Probe = () => ((answers = useAnswers(rs)), null)
  renderToStaticMarkup(<Probe />)
  return { answers: answers!, rerender: () => rs.splice(0, rs.length, ...shown()) }
}
const request = (id: string) => useReplica.getState().view.requests[id] as AgentRequest
const pick = { values: { pick: { type: 'choice' as const, option: 'a', label: 'A' } } }

describe('the receipt of a bundle', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(T0)
    const base = applyEvents(EMPTY_REPLICA, [created, ...IDS.map((id, i) => asked(2 + i, id))])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [], held_until: T0 + 6_000 })
  })
  afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('answered one by one, covers every answer of the visit, with Undo until the window of the first one closes', async () => {
    const reopen = vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [] } as never)
    const { answers } = visit()
    for (const id of IDS) {
      answers.send(request(id), pick)
      vi.setSystemTime(Date.now() + 1_000)
    }
    const closing = answers.sentInVisit()
    expect(closing.map((a) => a.id)).toEqual(IDS)
    expect(undoableUntil(closing)).toBe(T0 + UNDO_WINDOW_MS)

    await takeBack(closing, Date.now(), () => Promise.resolve(false))
    expect(reopen.mock.calls.map(([id]) => id).sort()).toEqual(IDS)
    for (const id of IDS) expect(request(id).state).toBe('pending')
  })

  it('closed by accept-all, covers the recommended answers and the one sent by hand before them', () => {
    const { answers, rerender } = visit()
    answers.send(request('r1'), pick)
    rerender()
    vi.setSystemTime(T0 + 2_000)
    let picked: string[] = []
    answers.accept((rs) => ((picked = rs.map((r) => r.id)), true))
    expect(picked).toEqual(['r2', 'r3'])
    const closing = answers.sentInVisit()
    expect(closing.map((a) => a.id)).toEqual(IDS)
    expect(undoableUntil(closing)).toBe(T0 + UNDO_WINDOW_MS)
  })

  it('leaves out an answer taken back on its line before the bundle closed', () => {
    const { answers } = visit()
    answers.send(request('r1'), pick)
    answers.undo(request('r1'))
    answers.send(request('r2'), pick)
    answers.send(request('r3'), pick)
    expect(answers.sentInVisit().map((a) => a.id)).toEqual(['r2', 'r3'])
  })
})
