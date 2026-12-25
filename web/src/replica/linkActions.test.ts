import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import { useToast } from '../ui/toast'
import { useWaitingAsk, dismissWaitingAsk } from './waiting'
import { updateIssue } from './actions'
import { addSubIssue, confirmClose, dismissCloseAsk, installCloseGate, linkIssues, markDuplicate, unlinkIssues, useCloseAsk } from './linkActions'
import { applyEvents } from './reducer'
import { useReplica } from './store'
import { EMPTY_REPLICA, type Issue, type IssueLink, type LogEvent, type Status } from './types'

let seq = 0
const created = (n: number, status: Status = 'todo', assignee: string | null = null): LogEvent => ({
  seq: ++seq,
  at: 1_000 + seq,
  actor: 'h',
  kind: 'issue.created',
  issue_key: `ZIR-${n}`,
  payload: { project_id: 'p1', number: n, epic_id: 'e1', title: `Issue ${n}`, description: '', status, assignee_id: assignee, labels: [], rank: `V${n}` },
})
const member = (id: string, kind: Member['kind']) => ({ id, kind, name: id, short: id, avatar: 'X', email: null, role: null, created_at: 0, revoked_at: null }) as Member
const joined = (m: Member): LogEvent => ({ seq: ++seq, at: 1, actor: 'h', kind: 'member.joined', issue_key: null, payload: m })

const given = (events: LogEvent[], links: IssueLink[] = []) => {
  const inOrder = [joined(member('h', 'human')), joined(member('a', 'agent')), ...events].map((e, i) => ({ ...e, seq: i + 1 }))
  const base = { ...applyEvents(EMPTY_REPLICA, inOrder), links }
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
  useSession.setState({ member: member('h', 'human') })
}
const shown = (key: string): Issue => useReplica.getState().view.issues[key]!
const links = () => useReplica.getState().view.links
const sub = (parent: number, child: number): IssueLink => ({ kind: 'parent', from: `ZIR-${child}`, to: `ZIR-${parent}` })
/** The server took it, and the log has not delivered it yet: the local copy stays on screen. */
/** The server's refusal of a move into Waiting without a note, in its words for agents. */
const needsNote = new ApiError(400, 'invalid', 'Moving to waiting needs a `note`')
const plain = (key: string) => `Could not put ${key} back in Waiting. Move it there with a note.`
const written = { events: [{ seq: 999, at: 9_999, actor: 'h', kind: 'issue.updated', issue_key: null, payload: {} } as LogEvent] }

beforeEach(() => {
  seq = 0
  useToast.setState({ toast: null })
  dismissCloseAsk()
  dismissWaitingAsk()
})
afterEach(() => vi.restoreAllMocks())

describe('linking', () => {
  it('shows a link at once and sends it from the side of `from`', async () => {
    given([created(1), created(2)])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    expect(await linkIssues('blocks', 'ZIR-1', 'ZIR-2')).toBe(true)
    expect(links()).toEqual([{ kind: 'blocks', from: 'ZIR-1', to: 'ZIR-2' }])
    expect(send).toHaveBeenCalledWith('ZIR-1', { add_links: [{ relation: 'blocks', key: 'ZIR-2' }] })
  })

  it('a sub-issue names its parent', async () => {
    given([created(1), created(2)])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await linkIssues('parent', 'ZIR-2', 'ZIR-1')
    expect(send).toHaveBeenCalledWith('ZIR-2', { add_links: [{ relation: 'parent', key: 'ZIR-1' }] })
  })

  it('says why a link cannot be made, and sends nothing', async () => {
    given([created(1), created(2)], [sub(1, 2)])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    expect(await linkIssues('blocks', 'ZIR-2', 'ZIR-1')).toBe(false)
    expect(send).not.toHaveBeenCalled()
    expect(useToast.getState().toast?.message).toMatch(/already linked/i)
  })

  it('takes a link away at once and sends the removal', async () => {
    given([created(1), created(2)], [sub(1, 2)])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await unlinkIssues(sub(1, 2))
    expect(links()).toEqual([])
    expect(send).toHaveBeenCalledWith('ZIR-2', { remove_links: [{ relation: 'parent', key: 'ZIR-1' }] })
  })

  it('offers Undo after an unlink, and Undo puts the link back', async () => {
    given([created(1), created(2)], [sub(1, 2)])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await unlinkIssues(sub(1, 2))
    const toast = useToast.getState().toast!
    expect(toast.message).toBe('ZIR-2 removed from ZIR-1')
    toast.undo!()
    await vi.waitFor(() => expect(links()).toEqual([sub(1, 2)]))
    expect(send).toHaveBeenLastCalledWith('ZIR-2', { add_links: [{ relation: 'parent', key: 'ZIR-1' }] })
  })

  it('says nothing and offers nothing when the removal fails', async () => {
    given([created(1), created(2)], [sub(1, 2)])
    vi.spyOn(api, 'updateIssue').mockRejectedValue(new Error('no'))
    await unlinkIssues(sub(1, 2))
    expect(useToast.getState().toast?.undo).toBeUndefined()
  })
})

describe('sub-issues', () => {
  it('a new sub-issue starts in Todo, in the project and epic of its parent, and is linked under it', async () => {
    given([created(1, 'in_progress')])
    const make = vi.spyOn(api, 'createIssue').mockResolvedValue({ events: [{ ...created(2), seq: 100 }], issue: { key: 'ZIR-2' } as Issue })
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    expect(await addSubIssue('ZIR-1', 'Write it')).toBe('ZIR-2')
    expect(make).toHaveBeenCalledWith({ project_id: 'p1', title: 'Write it', epic_id: 'e1', status: 'todo' })
    expect(send).toHaveBeenCalledWith('ZIR-2', { add_links: [{ relation: 'parent', key: 'ZIR-1' }] })
  })
})

describe('duplicates', () => {
  it('cancels the duplicate with the link, and Undo puts both back', async () => {
    given([created(1), created(2, 'in_progress')])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await markDuplicate('ZIR-2', 'ZIR-1')
    expect(shown('ZIR-2').status).toBe('canceled')
    expect(links()).toEqual([{ kind: 'duplicate_of', from: 'ZIR-2', to: 'ZIR-1' }])
    expect(send).toHaveBeenCalledWith('ZIR-2', { add_links: [{ relation: 'duplicate_of', key: 'ZIR-1' }] })

    useToast.getState().toast!.undo!()
    await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-2', { status: 'in_progress', remove_links: [{ relation: 'duplicate_of', key: 'ZIR-1' }] }))
  })

  it('Undo puts a Waiting duplicate back with no note asked or sent', async () => {
    given([created(1), created(2, 'waiting')])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await markDuplicate('ZIR-2', 'ZIR-1')
    useToast.getState().toast!.undo!()
    await vi.waitFor(() => expect(send).toHaveBeenLastCalledWith('ZIR-2', { status: 'waiting', remove_links: [{ relation: 'duplicate_of', key: 'ZIR-1' }] }))
    expect(useWaitingAsk.getState().ask).toBeNull()
  })

  it('says a refused Undo back into Waiting in plain words, and shows what the server holds', async () => {
    given([created(1), created(2, 'waiting')])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await markDuplicate('ZIR-2', 'ZIR-1')
    send.mockRejectedValue(needsNote)
    useToast.getState().toast!.undo!()
    await vi.waitFor(() => expect(useToast.getState().toast?.message).toBe(plain('ZIR-2')))
    expect(useReplica.getState().overlays.filter((o) => o.confirmedSeq === null)).toEqual([])
  })

  it("only links an agent's issue, because a human cannot move it", async () => {
    given([created(1), created(2, 'in_progress', 'a')])
    vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await markDuplicate('ZIR-2', 'ZIR-1')
    expect(shown('ZIR-2').status).toBe('in_progress')
    expect(links()).toHaveLength(1)
    expect(useToast.getState().toast?.message).toMatch(/stays open/)
  })
})

describe('closing a parent', () => {
  const parentWith = (...children: LogEvent[]) => given([created(1, 'in_progress'), ...children], children.map((c) => sub(1, Number(c.issue_key!.slice(4)))))

  it('asks first when sub-issues are open, and sends nothing yet', async () => {
    parentWith(created(2), created(3, 'done'))
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    const uninstall = installCloseGate()
    await updateIssue('ZIR-1', { status: 'done' })
    uninstall()
    expect(send).not.toHaveBeenCalled()
    expect(useCloseAsk.getState().ask).toMatchObject({ key: 'ZIR-1', status: 'done', close: ['ZIR-2'], stay: [] })
  })

  it('closes without asking when every sub-issue is finished', async () => {
    parentWith(created(2, 'canceled'))
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    const uninstall = installCloseGate()
    await updateIssue('ZIR-1', { status: 'done' })
    uninstall()
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'done' })
  })

  it("confirming closes the parent and the sub-issues a human may move in one request, and leaves an agent's open", async () => {
    parentWith(created(2), created(3, 'todo', 'a'))
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    const uninstall = installCloseGate()
    await updateIssue('ZIR-1', { status: 'done' })
    uninstall()
    await confirmClose(useCloseAsk.getState().ask!)
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'done', close_sub_issues: true })
    expect([shown('ZIR-1').status, shown('ZIR-2').status, shown('ZIR-3').status]).toEqual(['done', 'done', 'todo'])
    expect(useCloseAsk.getState().ask).toBeNull()
  })

  it('Undo restores the parent and every sub-issue it closed', async () => {
    parentWith(created(2, 'backlog'), created(3, 'in_review'))
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    const uninstall = installCloseGate()
    await updateIssue('ZIR-1', { status: 'canceled' })
    uninstall()
    await confirmClose(useCloseAsk.getState().ask!)
    send.mockClear()
    useToast.getState().toast!.undo!()
    await vi.waitFor(() => expect(send).toHaveBeenCalledTimes(3))
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'in_progress' })
    expect(send).toHaveBeenCalledWith('ZIR-2', { status: 'backlog' })
    expect(send).toHaveBeenCalledWith('ZIR-3', { status: 'in_review' })
  })

  const closed = async () => {
    given([created(1, 'waiting'), created(2, 'waiting')], [sub(1, 2)])
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    const uninstall = installCloseGate()
    await updateIssue('ZIR-1', { status: 'done' })
    uninstall()
    await confirmClose(useCloseAsk.getState().ask!)
    send.mockClear()
    return send
  }

  it('Undo puts a Waiting parent and Waiting sub-issues back with no note asked or sent', async () => {
    const send = await closed()
    const move = vi.spyOn(api, 'moveIssue').mockResolvedValue(written as never)
    useToast.getState().toast!.undo!()
    await vi.waitFor(() => expect(move).toHaveBeenCalledWith('ZIR-2', { status: 'waiting', after: 'ZIR-1' }))
    expect(send).toHaveBeenCalledWith('ZIR-1', { status: 'waiting' })
    expect(useWaitingAsk.getState().ask).toBeNull()
  })

  it('says which issue a refused Undo could not put back in Waiting', async () => {
    const send = await closed()
    send.mockResolvedValue(written)
    vi.spyOn(api, 'moveIssue').mockRejectedValue(needsNote)
    useToast.getState().toast!.undo!()
    await vi.waitFor(() => expect(useToast.getState().toast?.message).toBe(plain('ZIR-2')))
  })
})
