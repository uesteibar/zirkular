import { beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../../api'
import { applyEvents } from '../../replica/reducer'
import { useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../../replica/types'
import { useSession } from '../../session'
import { resetToasts } from '../../ui/toast'
import { lastToast } from '../../ui/toast.testkit'
import { ALREADY_LINKED, linkPullRequest, NOT_A_PULL_REQUEST, TOO_MANY, unlinkPullRequest } from './actions'

const created: LogEvent = {
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ZIR-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
}
const links = () => useReplica.getState().view.issues['ZIR-1']!.pull_requests
const PR = 'https://github.com/o/r/pull/1'

describe('linking pull requests', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })

  it('shows the link at once in its canonical form and sends only the link', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    expect(linkPullRequest('ZIR-1', ' https://www.github.com/o/r/pull/1/files ')).toBeNull()
    expect(links()).toEqual([PR])
    await vi.waitFor(() => expect(send).toHaveBeenCalledWith('ZIR-1', { pull_requests: { add: ['https://github.com/o/r/pull/1'] } }))
  })

  it('explains a paste that cannot go in and sends nothing', () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    send.mockClear()
    expect(linkPullRequest('ZIR-1', 'not a link')).toBe(NOT_A_PULL_REQUEST)
    linkPullRequest('ZIR-1', PR)
    expect(linkPullRequest('ZIR-1', PR + '/')).toBe(ALREADY_LINKED)
    for (let n = 2; n <= 10; n++) expect(linkPullRequest('ZIR-1', `https://github.com/o/r/pull/${n}`)).toBeNull()
    expect(linkPullRequest('ZIR-1', 'https://github.com/o/r/pull/11')).toBe(TOO_MANY)
    expect(links()).toHaveLength(10)
  })

  it('unlinks by URL', async () => {
    vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] })
    linkPullRequest('ZIR-1', PR)
    await unlinkPullRequest('ZIR-1', PR)
    expect(links()).toEqual([])
  })
})

describe('unlinking a pull request', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [created, { ...created, seq: 2, kind: 'issue.updated', payload: { pull_requests: { from: [], to: [PR] } } }])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
    resetToasts()
  })

  it('offers Undo, which links it again', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [{ seq: 999, at: 9_999, actor: 'u1', kind: 'issue.updated', issue_key: null, payload: {} }] })
    await unlinkPullRequest('ZIR-1', PR)
    expect(links()).toEqual([])
    lastToast()!.undo!()
    await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-1', { pull_requests: { add: [PR] } }))
    await vi.waitFor(() => expect(links()).toEqual([PR]))
  })
})
