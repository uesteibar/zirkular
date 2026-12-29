import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type MoveOutcome } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type Issue, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { issueWrite } from '../editor/useTextField'
import { fieldNamed, openField, TextField } from '../editor/textField'
import { commentDraft } from '../views/unsent'
import { saveText } from '../replica/actions'
import { useUi } from '../ui/state'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { setNavigator } from './navigator'
import { moveHold, moveNow, pickProject } from './move'
import { setCurrentWorkspace } from './workspace'

let seq = 0
const ev = (kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq: ++seq, at: seq, actor: 'u1', kind, issue_key, payload })
const created = (key: string, project: string, number: number) =>
  ev('issue.created', { project_id: project, number, epic_id: null, title: key, description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' }, key)

const view = () => useReplica.getState().view
const toast = () => lastToast()
const go = vi.fn()

/** What the server answers to a move or its undo: `gone` is deleted and `came` arrives. */
const written = (gone: string, came: string, project: string, number: number, kind: string) => {
  const issue: Issue = { ...view().issues[gone]!, key: came, project_id: project, number }
  const events = [
    ev('issue.deleted', { key: gone, title: issue.title, project_id: view().issues[gone]!.project_id }, gone),
    ev(kind, { from: gone, root: gone, issue, comments: [], requests: [], links: [], mentions: [] }, came),
  ]
  return { issue, events }
}
const outcome = (...issues: [string, string][]): MoveOutcome => ({
  issues: issues.map(([from, to]) => ({ from, to, title: from })),
  removed: { epics: [], links: [], assignees: [], requests: [] },
})

/** The page on screen, as the browser tells it. */
const onPage = (pathname: string) => vi.stubGlobal('location', { pathname })
const movesZir1 = () =>
  vi.spyOn(api, 'moveToProject').mockImplementation(async () => ({
    ...written('ZIR-1', 'WEB-1', 'p2', 1, 'issue.moved'),
    moved: outcome(['ZIR-1', 'WEB-1']),
  }))
const restoresZir1 = () => vi.spyOn(api, 'restoreIssue').mockImplementation(async () => written('WEB-1', 'ZIR-1', 'p1', 1, 'issue.restored'))

beforeEach(() => {
  seq = 0
  const base = applyEvents(EMPTY_REPLICA, [
    ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
    ev('project.created', { id: 'p2', key: 'WEB', name: 'Website' }),
    created('ZIR-1', 'p1', 1),
    created('ZIR-2', 'p1', 2),
    created('ZIR-3', 'p1', 3),
    ev('issue.linked', { kind: 'parent', from: 'ZIR-3', to: 'ZIR-2' }, 'ZIR-3'),
  ])
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1', kind: 'human' } as Member })
  useUi.setState({ moving: null })
  resetToasts()
  setCurrentWorkspace('acme')
  setNavigator(go)
  go.mockReset()
})
afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  setCurrentWorkspace('')
})

describe('what holds a move back', () => {
  const NOW = 1000
  const claim = (key: string, member: string, expires_at: number) => {
    const next = applyEvents(view(), [
      ev('member.joined', { id: member, kind: 'agent', name: member === 'a1' ? 'Forge' : 'Scout', short: member, avatar: 'orbit', email: null, role: null }),
      ev('issue.claimed', { member, session: 's', expires_at }, key),
    ])
    useReplica.setState({ base: next, view: next })
  }

  it('is nothing for an issue nobody has claimed, or whose claim went stale', () => {
    expect(moveHold(view(), 'ZIR-1', NOW)).toBeNull()
    claim('ZIR-1', 'a1', NOW)
    expect(moveHold(view(), 'ZIR-1', NOW)).toBeNull()
  })

  it('names who is working on the issue', () => {
    claim('ZIR-1', 'a1', NOW + 1)
    expect(moveHold(view(), 'ZIR-1', NOW)).toBe('Forge is working on it')
  })

  it('names the sub-issue someone is working on, which would move along', () => {
    claim('ZIR-3', 'a2', NOW + 1)
    expect(moveHold(view(), 'ZIR-2', NOW)).toBe('Scout is working on ZIR-3')
    expect(moveHold(view(), 'ZIR-3', NOW)).toBe('Scout is working on it')
    expect(moveHold(view(), 'ZIR-1', NOW)).toBeNull()
  })
})

describe('picking a project for an issue', () => {
  it('does nothing for the project the issue is in', () => {
    const send = vi.spyOn(api, 'moveToProject')
    pickProject('ZIR-1', 'p1')
    expect(send).not.toHaveBeenCalled()
    expect(useUi.getState().moving).toBeNull()
  })

  it('moves an issue without sub-issues at once and offers the Undo', async () => {
    const send = movesZir1()
    pickProject('ZIR-1', 'p2')
    expect(Object.keys(view().issues)).toContain('ZIR-1')
    await vi.waitFor(() => expect(toast()).not.toBeNull())
    expect(send).toHaveBeenCalledWith('ZIR-1', 'p2')
    expect(Object.keys(view().issues).sort()).toEqual(['WEB-1', 'ZIR-2', 'ZIR-3'])
    expect(toast()?.message).toBe('Moved to Website as WEB-1')
    expect(toast()?.undo).toBeDefined()
    expect(useUi.getState().moving).toBeNull()
  })

  it('moves a sub-issue alone at once too', () => {
    // A refusal: a move that never answered would hold the later ones of this issue.
    const send = vi.spyOn(api, 'moveToProject').mockRejectedValue(new Error('no'))
    pickProject('ZIR-3', 'p2')
    expect(send).toHaveBeenCalledWith('ZIR-3', 'p2')
  })

  it('asks first when sub-issues go with it', () => {
    const send = vi.spyOn(api, 'moveToProject')
    pickProject('ZIR-2', 'p2')
    expect(send).not.toHaveBeenCalled()
    expect(useUi.getState().moving).toEqual({ key: 'ZIR-2', project: 'p2' })
  })

  it('takes someone on the page of the issue to the new key, replacing the page', async () => {
    movesZir1()
    onPage('/acme/issue/ZIR-1')
    await moveNow('ZIR-1', 'p2')
    expect(go.mock.calls).toEqual([['/acme/issue/WEB-1', { replace: true }]])
  })

  it('takes someone on the page of a sub-issue that goes along to its new key', async () => {
    vi.spyOn(api, 'moveToProject').mockImplementation(async () => {
      const root = written('ZIR-2', 'WEB-1', 'p2', 1, 'issue.moved')
      const sub = written('ZIR-3', 'WEB-2', 'p2', 2, 'issue.moved')
      return { issue: root.issue, events: [...root.events, ...sub.events], moved: outcome(['ZIR-2', 'WEB-1'], ['ZIR-3', 'WEB-2']) }
    })
    onPage('/acme/issue/ZIR-3')
    await moveNow('ZIR-2', 'p2')
    expect(go.mock.calls).toEqual([['/acme/issue/WEB-2', { replace: true }]])
  })

  it.each(['/acme/project/p1', '/acme/inbox/ZIR-1', '/acme/issue/ZIR-2'])('leaves someone at %s where they are, for the move and for its Undo', async (page) => {
    movesZir1()
    restoresZir1()
    onPage(page)
    await moveNow('ZIR-1', 'p2')
    toast()!.undo!()
    await vi.waitFor(() => expect(Object.keys(view().issues)).toContain('ZIR-1'))
    expect(go).not.toHaveBeenCalled()
  })

  it('brings the old key back with Undo, in the workspace it moved in, for someone on the page of the copy', async () => {
    movesZir1()
    const back = restoresZir1()
    await moveNow('ZIR-1', 'p2')
    setCurrentWorkspace('other')
    onPage('/acme/issue/WEB-1')
    toast()!.undo!()
    await vi.waitFor(() => expect(go).toHaveBeenCalled())
    expect(back).toHaveBeenCalledWith('ZIR-1')
    expect(Object.keys(view().issues).sort()).toEqual(['ZIR-1', 'ZIR-2', 'ZIR-3'])
    expect(go.mock.calls).toEqual([['/acme/issue/ZIR-1', { replace: true }]])
  })

  it('says in plain words that a claim stops the Undo, where the server names a tool for agents', async () => {
    movesZir1()
    const refusal = 'WEB-1 is claimed by you (session s1), so the move cannot be undone: release it (release_issue), then undo'
    vi.spyOn(api, 'restoreIssue').mockRejectedValue(new ApiError(409, 'claimed', refusal))
    await moveNow('ZIR-1', 'p2')
    toast()!.undo!()
    await vi.waitFor(() => expect(toast()?.message).toBe('The move cannot be undone while an issue in it is claimed'))
  })

  it('says why a move did not happen, and changes nothing', async () => {
    vi.spyOn(api, 'moveToProject').mockRejectedValue(new ApiError(0, 'offline', 'You are offline'))
    pickProject('ZIR-1', 'p2')
    await vi.waitFor(() => expect(toast()).not.toBeNull())
    expect(toast()?.message).toBe('You are offline')
    expect(Object.keys(view().issues)).toContain('ZIR-1')
    expect(go).not.toHaveBeenCalled()
  })
})

describe('what was typed on an issue that moves', () => {
  it('is saved on the new key, and never on the old one', async () => {
    movesZir1()
    const saved = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] } as never)
    const name = 'the title of ZIR-1'
    const field = fieldNamed(name, () => new TextField({ stored: 'ZIR-1', write: (to) => issueWrite('ZIR-1', 'title')(to, { keepalive: false }), onError: () => {} }))
    const close = openField(name, field)
    field.focus()
    field.type('typed just now', 'typed just now')

    await moveNow('ZIR-1', 'p2')
    close()

    expect(saved.mock.calls.map(([key, patch]) => [key, patch])).toEqual([['WEB-1', { title: 'typed just now' }]])
    expect(view().issues['WEB-1']!.title).toBe('typed just now')
  })

  it('keeps the comment being written, under the new key', async () => {
    movesZir1()
    const kept = new Map<string, string>()
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => kept.get(k) ?? null,
      setItem: (k: string, v: string) => void kept.set(k, v),
      removeItem: (k: string) => void kept.delete(k),
      get length() {
        return kept.size
      },
      key: (i: number) => [...kept.keys()][i] ?? null,
    })
    commentDraft('ZIR-1').write({ body: 'half a thought', files: [], reply: null })

    await moveNow('ZIR-1', 'p2')

    expect(commentDraft('WEB-1').read()?.body).toBe('half a thought')
    expect(commentDraft('ZIR-1').read()).toBeUndefined()
  })

  it('goes to the old key again once the move is undone', async () => {
    movesZir1()
    restoresZir1()
    const saved = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [] } as never)
    await moveNow('ZIR-1', 'p2')
    toast()!.undo!()
    await vi.waitFor(() => expect(view().issues['ZIR-1']).toBeDefined())

    await saveText('ZIR-1', 'title', 'after the undo')

    expect(saved.mock.calls.map(([key]) => key)).toEqual(['ZIR-1'])
  })

  it('has a write that is already on its way answered before the move goes out', async () => {
    let answer!: () => void
    vi.spyOn(api, 'updateIssue').mockReturnValue(new Promise((resolve) => (answer = () => resolve({ events: [] } as never))))
    const send = movesZir1()
    void saveText('ZIR-1', 'title', 'sent on blur')

    const moving = moveNow('ZIR-1', 'p2')
    await Promise.resolve()
    expect(send).not.toHaveBeenCalled()
    answer()
    await moving

    expect(send).toHaveBeenCalled()
  })
})
