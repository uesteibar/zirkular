import { beforeEach, describe, expect, it } from 'vitest'
import { applyEvents, KIND, mergeHistory } from './reducer'
import { commit, commitAfter, localEvent, receiveEvents, useReplica, wipeReplica } from './store'
import { EMPTY_REPLICA, type LogEvent } from './types'

const KEY = 'ZIR-1'

const event = (seq: number, kind: string, payload: object): LogEvent => ({ seq, at: seq * 1_000, actor: 'u1', kind, issue_key: KEY, payload })

const created = event(1, KIND.issueCreated, { project_id: 'p1', number: 1, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' })

const comment = (body: string) => localEvent('u1', KIND.commentCreated, KEY, { id: 'local-1', body, mentions: [], attachments: [], local: true })
const logged = (seq: number, body: string) => event(seq, KIND.commentCreated, { id: `c${seq}`, body, mentions: [] })

const status = (from: string, to: string) => localEvent('u1', KIND.issueUpdated, KEY, { status: { from, to } })
const moved = (seq: number, from: string, to: string) => event(seq, KIND.issueUpdated, { status: { from, to } })

/** What the activity list of the issue shows: comment bodies and the values each line wrote. */
const lines = () =>
  (useReplica.getState().view.history[KEY] ?? [])
    .slice(1)
    .map((e) => e.payload.body ?? Object.entries(e.payload as Record<string, { to: unknown }>).map(([f, c]) => `${f}=${String(c.to)}`).join(','))

/** A write whose answer waits for the test. */
function held(local: LogEvent[]) {
  let answer!: (events: LogEvent[]) => void
  let refuse!: () => void
  const done = commit(
    local,
    () =>
      new Promise((resolve, reject) => {
        answer = (events) => resolve({ events })
        refuse = () => reject(new Error('nope'))
      }),
    true,
  )
  return { done, answer: (...events: LogEvent[]) => (answer(events), done), refuse: () => (refuse(), done) }
}

describe('a write whose event is in the log before its answer', () => {
  beforeEach(async () => {
    await wipeReplica()
    const base = applyEvents(EMPTY_REPLICA, [created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  })

  it('shows a comment once before, while and after the answer arrives', async () => {
    const write = held([comment(' hello ')])
    expect(lines()).toEqual([' hello '])
    receiveEvents([logged(2, 'hello')])
    expect(lines()).toEqual(['hello'])
    await write.answer(logged(2, 'hello'))
    expect(lines()).toEqual(['hello'])
  })

  it('shows a status change once', async () => {
    const write = held([status('todo', 'done')])
    receiveEvents([moved(2, 'todo', 'done')])
    expect(lines()).toEqual(['status=done'])
    await write.answer(moved(2, 'todo', 'done'))
    expect(lines()).toEqual(['status=done'])
  })

  it('shows it once when the answer comes first', async () => {
    const write = held([comment('hello')])
    await write.answer(logged(2, 'hello'))
    expect(lines()).toEqual(['hello'])
    receiveEvents([logged(2, 'hello')])
    expect(lines()).toEqual(['hello'])
  })

  it('shows two equal comments in flight as two at every moment', async () => {
    const first = held([comment('+1')])
    const second = held([comment('+1')])
    expect(lines()).toEqual(['+1', '+1'])
    receiveEvents([logged(2, '+1')])
    expect(lines()).toEqual(['+1', '+1'])
    await first.answer(logged(2, '+1'))
    expect(lines()).toEqual(['+1', '+1'])
    receiveEvents([logged(3, '+1')])
    expect(lines()).toEqual(['+1', '+1'])
    await second.answer(logged(3, '+1'))
    expect(lines()).toEqual(['+1', '+1'])
  })

  it('keeps two equal comments as two when the later one is answered first', async () => {
    const first = held([comment('+1')])
    const second = held([comment('+1')])
    receiveEvents([logged(2, '+1')])
    await second.answer(logged(3, '+1'))
    expect(lines()).toEqual(['+1', '+1'])
    receiveEvents([logged(3, '+1')])
    await first.answer(logged(2, '+1'))
    expect(lines()).toEqual(['+1', '+1'])
  })

  it('does not take an earlier equal comment for the new one', () => {
    receiveEvents([logged(2, '+1')])
    void held([comment('+1')])
    expect(lines()).toEqual(['+1', '+1'])
  })

  it('keeps a refused comment out, and an equal one in the log stays', async () => {
    const write = held([comment('hello')])
    receiveEvents([logged(2, 'other')])
    expect(lines()).toEqual(['other', 'hello'])
    await write.refuse()
    expect(lines()).toEqual(['other'])
  })

  it('shows it once when the history fetch brings it, and once when the stream follows', () => {
    void held([comment('hello')])
    useReplica.setState({ base: mergeHistory(useReplica.getState().base, KEY, [created, logged(2, 'hello')]) })
    receiveEvents([logged(2, 'hello')])
    expect(lines()).toEqual(['hello'])
  })

  it('shows each field once when one change is logged as two events', () => {
    void held([localEvent('u1', KIND.issueUpdated, KEY, { status: { from: 'todo', to: 'done' }, complexity: { from: null, to: 's' } })])
    receiveEvents([moved(2, 'todo', 'done')])
    expect(lines()).toEqual(['status=done', 'complexity=s'])
    receiveEvents([event(3, KIND.issueUpdated, { complexity: { from: null, to: 's' } })])
    expect(lines()).toEqual(['status=done', 'complexity=s'])
  })

  it.each([
    ['pause', KIND.issuePaused, {}, { reason: 'x' }],
    ['resume', KIND.issueResumed, {}, {}],
    ['release', KIND.issueReleased, { reason: 'released' }, { reason: 'released' }],
    ['link', KIND.issueLinked, { kind: 'blocks', from: KEY, to: 'ZIR-2' }, { kind: 'blocks', from: KEY, to: 'ZIR-2' }],
    ['unlink of a relation held the other way round', KIND.issueUnlinked, { kind: 'relates', from: KEY, to: 'ZIR-2' }, { kind: 'relates', from: 'ZIR-2', to: KEY }],
    ['request answer', KIND.requestAnswered, { id: 'q1', text: 'yes' }, { id: 'q1', text: 'yes' }],
    ['request reopen', KIND.requestReopened, { id: 'q1' }, { id: 'q1' }],
    ['file removal', KIND.fileRemoved, { id: 'f1' }, { id: 'f1' }],
  ])('shows one line for a %s', (_, kind, local, real) => {
    void held([localEvent('u1', kind, KEY, local)])
    receiveEvents([event(2, kind, real)])
    expect(useReplica.getState().view.history[KEY]!.filter((e) => e.kind === kind)).toHaveLength(1)
  })

  it('shows the Undo of a write in flight', async () => {
    let answer!: (v: { events: LogEvent[] }) => void
    const sent = commit([status('todo', 'done')], () => new Promise((r) => (answer = r)))
    const undone = commitAfter(sent, [status('done', 'todo')], () => new Promise(() => {}))
    receiveEvents([moved(2, 'todo', 'done')])
    expect(useReplica.getState().view.issues[KEY]!.status).toBe('todo')
    expect(lines()).toEqual(['status=done', 'status=todo'])
    answer({ events: [moved(2, 'todo', 'done')] })
    await sent
    void undone
    expect(lines()).toEqual(['status=done', 'status=todo'])
  })
})
