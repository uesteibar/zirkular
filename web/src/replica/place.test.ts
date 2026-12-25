import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { moveIssue, updateIssue } from './actions'
import { confirmClose, markDuplicate } from './linkActions'
import { applyEvents, KIND } from './reducer'
import type { Lane } from './move'
import { byRank } from './select'
import { receiveEvents, useReplica, wipeReplica } from './store'
import { EMPTY_REPLICA, type LogEvent, type Status } from './types'

const ME = 'u1'
const SOMEONE = 'u2'
const event = (seq: number, kind: string, key: string, payload: unknown, actor = ME): LogEvent => ({ seq, at: seq * 1_000, actor, kind, issue_key: key, payload })
const status = (seq: number, key: string, from: Status, to: Status, actor = ME) => event(seq, KIND.issueUpdated, key, { status: { from, to } }, actor)
const ranked = (seq: number, key: string, rank: string, actor = ME) => event(seq, KIND.issueRanked, key, { rank }, actor)

const inColumn = (s: Status) =>
  Object.values(useReplica.getState().view.issues)
    .filter((i) => i.status === s)
    .sort(byRank)
    .map((i) => i.key)

/** One board: the keys of each column from top to bottom. The log has come to `HEAD`. */
const HEAD = 100
function board(columns: Partial<Record<Status, string[]>>) {
  const cards = Object.entries(columns).flatMap(([s, keys]) => keys.map((key, i) => ({ key, status: s as Status, rank: 'KRZ'[i]! })))
  const made = cards.map((c, i) =>
    event(i + 1, 'issue.created', c.key, { project_id: 'p1', number: Number(c.key.slice(5)), epic_id: null, title: c.key, description: '', status: c.status, assignee_id: null, labels: [], rank: c.rank }),
  )
  const base = { ...applyEvents(EMPTY_REPLICA, made), seq: HEAD }
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready' })
}

/** Every order the column had on screen from now on, without the repeats. */
function orders(s: Status) {
  const seen = [inColumn(s)]
  const stop = useReplica.subscribe(() => {
    const now = inColumn(s)
    if (now.join() !== seen.at(-1)!.join()) seen.push(now)
  })
  stops.push(stop)
  return seen
}
const stops: (() => void)[] = []

beforeEach(async () => {
  await wipeReplica()
  useSession.setState({ member: { id: ME } as Member })
  resetToasts()
})
afterEach(() => {
  stops.splice(0).forEach((stop) => stop())
  vi.restoreAllMocks()
})

const undo = () => lastToast()!.undo!()
const left = new ApiError(422, 'unprocessable', 'ACME-1 is not in the todo column of this project')
const NOTE = { note: 'The parts, from Acme' }

describe('a card that changes column goes straight to its place', () => {
  it('a status change shows on top of the new column, and stays there when the log brings the place', async () => {
    board({ todo: ['ACME-1', 'ACME-2'], in_review: ['ACME-3', 'ACME-4'] })
    const seen = orders('in_review')
    const events = [status(101, 'ACME-2', 'todo', 'in_review'), ranked(102, 'ACME-2', 'A')]
    vi.spyOn(api, 'updateIssue').mockResolvedValue({ events })
    await updateIssue('ACME-2', { status: 'in_review' })
    receiveEvents([events[0]!])
    receiveEvents([events[1]!])
    expect(seen).toEqual([['ACME-3', 'ACME-4'], ['ACME-2', 'ACME-3', 'ACME-4']])
    expect(useReplica.getState().overlays).toEqual([])
  })

  it('a parent and its sub-issues close to the top: the parent, then the sub-issues from the last number to the first', async () => {
    board({ todo: ['ACME-1', 'ACME-3', 'ACME-2'], done: ['ACME-9'] })
    const seen = orders('done')
    const events = [
      ...['ACME-1', 'ACME-2', 'ACME-3'].map((key, i) => status(101 + i, key, 'todo', 'done')),
      ranked(104, 'ACME-1', '3'),
      ranked(105, 'ACME-2', 'A'),
      ranked(106, 'ACME-3', '5'),
    ]
    vi.spyOn(api, 'updateIssue').mockResolvedValue({ events })
    await confirmClose({ key: 'ACME-1', status: 'done', close: ['ACME-3', 'ACME-2'], stay: [] })
    receiveEvents(events)
    expect(seen).toEqual([['ACME-9'], ['ACME-1', 'ACME-3', 'ACME-2', 'ACME-9']])
  })

  it('a duplicate shows on top of Canceled', async () => {
    board({ todo: ['ACME-1', 'ACME-2'], canceled: ['ACME-3'] })
    vi.spyOn(api, 'updateIssue').mockReturnValue(new Promise(() => {}))
    void markDuplicate('ACME-2', 'ACME-1')
    expect(inColumn('canceled')).toEqual(['ACME-2', 'ACME-3'])
  })

  it('the place someone else gives it after mine shows while my answer is still out', () => {
    board({ todo: ['ACME-1'], in_review: ['ACME-3', 'ACME-4'] })
    vi.spyOn(api, 'updateIssue').mockReturnValue(new Promise(() => {}))
    void updateIssue('ACME-1', { status: 'in_review' })
    receiveEvents([status(101, 'ACME-1', 'todo', 'in_review'), ranked(102, 'ACME-1', 'A'), ranked(103, 'ACME-1', 'z', SOMEONE)])
    expect(inColumn('in_review')).toEqual(['ACME-3', 'ACME-4', 'ACME-1'])
  })
})

describe('Undo puts a card back in its place', () => {
  const COLUMN = ['ACME-1', 'ACME-2', 'ACME-3']
  const refusals = { left, note: new ApiError(400, 'invalid', 'Moving to waiting needs a `note`') }

  /** ACME-2 went from the middle of To do to Waiting, and the log has it. */
  async function toWaiting(change: () => Promise<boolean> = () => updateIssue('ACME-2', { status: 'waiting', ...NOTE })) {
    const events = [status(101, 'ACME-2', 'todo', 'waiting'), ranked(102, 'ACME-2', 'V')]
    const patch = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events })
    const move = vi.spyOn(api, 'moveIssue').mockResolvedValue({ events })
    await change()
    receiveEvents(events)
    patch.mockReset().mockReturnValue(new Promise(() => {}))
    move.mockReset().mockReturnValue(new Promise(() => {}))
    return { patch, move }
  }

  it.each([
    ['a status change', () => updateIssue('ACME-2', { status: 'waiting', ...NOTE })],
    ['a drag', () => moveIssue('ACME-2', { status: 'waiting' }, NOTE.note)],
  ])('of %s: under the card that was above it', async (_, change) => {
    board({ todo: COLUMN })
    const { patch, move } = await toWaiting(change)
    undo()
    expect(inColumn('todo')).toEqual(COLUMN)
    expect(move.mock.calls).toEqual([['ACME-2', { status: 'todo', after: 'ACME-1' }]])
    expect(patch).not.toHaveBeenCalled()
  })

  it('above the card that was below it, when the one above has left', async () => {
    board({ todo: [...COLUMN] })
    const { move } = await toWaiting()
    receiveEvents([status(103, 'ACME-1', 'todo', 'done', SOMEONE)])
    undo()
    expect(inColumn('todo')).toEqual(['ACME-2', 'ACME-3'])
    expect(move.mock.calls).toEqual([['ACME-2', { status: 'todo', before: 'ACME-3' }]])
  })

  it('on top, when both have left', async () => {
    board({ todo: COLUMN, backlog: ['ACME-8'] })
    const { patch, move } = await toWaiting()
    receiveEvents([status(103, 'ACME-1', 'todo', 'done', SOMEONE), status(104, 'ACME-3', 'todo', 'done', SOMEONE), status(105, 'ACME-8', 'backlog', 'todo', SOMEONE)])
    undo()
    expect(inColumn('todo')).toEqual(['ACME-2', 'ACME-8'])
    expect(patch.mock.calls).toEqual([['ACME-2', { status: 'todo' }]])
    expect(move).not.toHaveBeenCalled()
  })

  it('without a place, when the server finds that the neighbour has just left', async () => {
    board({ todo: COLUMN })
    const { patch, move } = await toWaiting()
    move.mockRejectedValue(refusals.left)
    undo()
    await vi.waitFor(() => expect(patch.mock.calls).toEqual([['ACME-2', { status: 'todo' }]]))
    expect(inColumn('todo')).toContain('ACME-2')
  })

  it('a closed parent and its sub-issues, neighbours of each other, each to its own', async () => {
    const before = ['ACME-9', 'ACME-3', 'ACME-1']
    board({ todo: before })
    const events = before.slice(1).map((key, i) => status(101 + i, key, 'todo', 'done'))
    vi.spyOn(api, 'updateIssue').mockResolvedValue({ events })
    await confirmClose({ key: 'ACME-1', status: 'done', close: ['ACME-3'], stay: [] })
    receiveEvents(events)
    const move = vi.spyOn(api, 'moveIssue').mockResolvedValue({ events: [status(103, 'ACME-3', 'done', 'todo')] })
    undo()
    expect(inColumn('todo')).toEqual(before)
    await vi.waitFor(() =>
      expect(move.mock.calls).toEqual([
        ['ACME-3', { status: 'todo', after: 'ACME-9' }],
        ['ACME-1', { status: 'todo', after: 'ACME-3' }],
      ]),
    )
  })

  describe('of a drag that changed the lane too', () => {
    const BOT = 'bot'
    const gone = new ApiError(422, 'unprocessable', 'epic e1 not found')
    const lane = () => {
      const { epic_id, assignee_id } = useReplica.getState().view.issues['ACME-2']!
      return { epic_id, assignee_id }
    }

    /** ACME-2 went from the lane of `from` in To do to the one of `to` in Waiting, and the log has it. */
    async function dragged(from: Lane, to: Lane) {
      board({ todo: COLUMN })
      const update = (seq: number, was: Lane, now: Lane) =>
        event(seq, KIND.issueUpdated, 'ACME-2', { ...(now.epic_id && { epic: { from: was.epic_id ?? null, to: now.epic_id } }), ...(now.assignee_id && { assignee: { from: was.assignee_id ?? null, to: now.assignee_id } }) })
      receiveEvents([
        ...['e1', 'e2'].map((id, i) => event(101 + i, KIND.epicCreated, '', { id, project_id: 'p1', name: `Epic ${id}` })),
        event(103, KIND.memberJoined, '', { id: SOMEONE, name: 'Jon', short: 'Jon', kind: 'human' }),
        event(104, KIND.memberJoined, '', { id: BOT, name: 'Bot', short: 'Bot', kind: 'agent' }),
        update(105, {}, from),
      ])
      const moved = [status(106, 'ACME-2', 'todo', 'waiting'), ranked(107, 'ACME-2', 'V')]
      const laned = [update(108, from, to)]
      const patch = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: laned })
      const move = vi.spyOn(api, 'moveIssue').mockResolvedValue({ events: moved })
      await moveIssue('ACME-2', { status: 'waiting', lane: to }, NOTE.note)
      receiveEvents([...moved, ...laned])
      const sent: unknown[] = []
      patch.mockReset().mockImplementation(async (_, body) => (sent.push(body), { events: [] }))
      move.mockReset().mockImplementation(async (_, body) => (sent.push(body), { events: [status(120, 'ACME-2', 'waiting', 'todo')] }))
      return { patch, sent }
    }
    const BACK = { status: 'todo', after: 'ACME-1' }

    it.each<[string, Lane, Lane]>([
      ['epic', { epic_id: 'e1' }, { epic_id: 'e2' }],
      ['assignee, before the card moves: only the agent moves what it has', { assignee_id: SOMEONE }, { assignee_id: BOT }],
    ])('gives back the %s', async (_, from, to) => {
      const { sent } = await dragged(from, to)
      undo()
      expect(inColumn('todo')).toEqual(COLUMN)
      expect(lane()).toMatchObject(from)
      expect(useReplica.getState().overlays).toHaveLength(1)
      await vi.waitFor(() => expect(sent).toEqual([from, BACK]))
    })

    it.each<[string, Lane, Lane, LogEvent, Lane]>([
      ['an epic deleted since', { epic_id: 'e1' }, { epic_id: 'e2' }, event(109, KIND.epicDeleted, '', { id: 'e1' }, SOMEONE), { epic_id: null }],
      ['an epic archived since', { epic_id: 'e1' }, { epic_id: 'e2' }, event(109, KIND.epicUpdated, '', { id: 'e1', archived: true }, SOMEONE), { epic_id: null }],
      ['someone who has left', { assignee_id: SOMEONE }, { assignee_id: BOT }, event(109, KIND.memberRevoked, '', { id: SOMEONE }), { assignee_id: null }],
    ])('leaves out %s, and the card goes back all the same', async (_, from, to, left, none) => {
      const { sent } = await dragged(from, to)
      receiveEvents([left])
      undo()
      expect(inColumn('todo')).toEqual(COLUMN)
      expect(lane()).toMatchObject(none)
      await vi.waitFor(() => expect(sent).toEqual([none, BACK]))
    })

    it('leaves out an epic that only the server knows is gone', async () => {
      const { patch, sent } = await dragged({ epic_id: 'e1' }, { epic_id: 'e2' })
      patch.mockRejectedValueOnce(gone)
      undo()
      await vi.waitFor(() => expect(sent).toEqual([{ epic_id: null }, BACK]))
      expect(patch.mock.calls[0]).toEqual(['ACME-2', { epic_id: 'e1' }])
      expect(inColumn('todo')).toEqual(COLUMN)
    })

    it('shows the card with no epic from when the log says that its epic is gone, before the log has the Undo', async () => {
      const { patch, sent } = await dragged({ epic_id: 'e1' }, { epic_id: 'e2' })
      patch.mockRejectedValueOnce(gone)
      undo()
      await vi.waitFor(() => expect(sent).toHaveLength(2))
      receiveEvents([event(109, KIND.epicDeleted, '', { id: 'e1' }, SOMEONE)])
      expect(useReplica.getState().overlays).toHaveLength(1)
      expect(lane()).toMatchObject({ epic_id: null })
      expect(inColumn('todo')).toEqual(COLUMN)
    })
  })

  describe('a duplicate', () => {
    const link = { kind: 'duplicate_of', from: 'ACME-2', to: 'ACME-9' }
    const unlink = { remove_links: [{ relation: 'duplicate_of', key: 'ACME-9' }] }

    async function marked(from: Status) {
      board({ [from]: COLUMN, backlog: ['ACME-9'] })
      const events = [status(101, 'ACME-2', from, 'canceled'), event(102, KIND.issueLinked, 'ACME-2', link)]
      const patch = vi.spyOn(api, 'updateIssue').mockResolvedValue({ events })
      const move = vi.spyOn(api, 'moveIssue')
      await markDuplicate('ACME-2', 'ACME-9')
      receiveEvents(events)
      patch.mockReset()
      return { patch, move }
    }

    it('goes back to its place and loses the link, as one change on screen', async () => {
      const { patch, move } = await marked('todo')
      move.mockResolvedValue({ events: [status(103, 'ACME-2', 'canceled', 'todo')] })
      patch.mockResolvedValue({ events: [event(104, KIND.issueUnlinked, 'ACME-2', link)] })
      undo()
      expect(inColumn('todo')).toEqual(COLUMN)
      expect(useReplica.getState().view.links).toEqual([])
      expect(useReplica.getState().overlays).toHaveLength(1)
      await vi.waitFor(() => expect(patch.mock.calls).toEqual([['ACME-2', unlink]]))
      expect(move.mock.calls).toEqual([['ACME-2', { status: 'todo', after: 'ACME-1' }]])
    })

    it('goes back in one write when the neighbour has just left', async () => {
      const { patch, move } = await marked('todo')
      move.mockRejectedValue(refusals.left)
      patch.mockReturnValue(new Promise(() => {}))
      undo()
      await vi.waitFor(() => expect(patch.mock.calls).toEqual([['ACME-2', { status: 'todo', ...unlink }]]))
    })

    it('says in plain words that Waiting wants a note, and keeps the link', async () => {
      const { patch, move } = await marked('waiting')
      move.mockRejectedValue(refusals.note)
      undo()
      await vi.waitFor(() => expect(lastToast()?.message).toBe('Could not put ACME-2 back in Waiting. Move it there with a note.'))
      expect(patch).not.toHaveBeenCalled()
      expect(useReplica.getState().view.links).toEqual([link])
    })
  })
})
