import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { KIND } from '../../replica/reducer'
import type { LogEvent } from '../../replica/types'
import { useToast } from '../../ui/toast'
import type { InboxRow } from './rows'
import { INBOX_REFETCH_MS, inboxEvents, markInbox, startInbox, stopInbox, useInbox } from './store'

const ME = 'm_me'

const row = (key: string, seq: number, over: Partial<InboxRow> = {}): InboxRow => {
  const n = { seq, at: seq, actor: 'm_b', kind: 'mention' as const, comment_id: 'c' + seq }
  return { issue_key: key, latest: n, text: '', count: 1, unread: true, read_through: 0, archived_through: 0, notifications: [n], ...over }
}

const reply = (body: unknown, status = 200) => ({ ok: status < 400, status, json: () => Promise.resolve(body) }) as Response

/** A fetch whose answers the test hands out one by one, in the order the requests went. */
function deferredFetch() {
  const calls: { url: string; body: unknown; answer: (body: unknown, status?: number) => void }[] = []
  const fn = vi.fn((url: string, init?: RequestInit) =>
    new Promise<Response>((resolve) => calls.push({ url, body: init?.body ? JSON.parse(init.body as string) : undefined, answer: (b, s) => resolve(reply(b, s)) })),
  )
  vi.stubGlobal('fetch', fn)
  return calls
}

const settle = () => new Promise((r) => setTimeout(r, 0))
const keys = () => useInbox.getState().rows.map((r) => r.issue_key)
const mark = (seq: number, actor = ME): LogEvent => ({ seq, at: seq, actor, kind: KIND.inboxMarked, issue_key: null, payload: { marks: [] } })

afterEach(() => {
  stopInbox()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe('markInbox', () => {
  let calls: ReturnType<typeof deferredFetch>

  beforeEach(async () => {
    calls = deferredFetch()
    startInbox(ME)
    calls.shift()!.answer({ rows: [row('A-1', 9), row('A-2', 8)] })
    await settle()
  })

  it('shows the marks at once, sends one write, then takes the rows the server answers', async () => {
    void markInbox([{ issue_key: 'A-1', read_through: 9, archived_through: 9 }])
    expect(keys()).toEqual(['A-2'])
    expect(calls).toHaveLength(1)
    expect(calls[0]!.url).toBe('/api/me/inbox/marks')
    expect(calls[0]!.body).toEqual({ marks: [{ issue_key: 'A-1', read_through: 9, archived_through: 9 }] })
    calls.shift()!.answer({ rows: [row('A-2', 8), row('A-3', 7)], events: [{ seq: 10 }] })
    await settle()
    expect(keys()).toEqual(['A-2', 'A-3'])
  })

  it('sends a write once the one before it is answered, so an Undo lands after its action, and keeps the later one on screen', async () => {
    void markInbox([{ issue_key: 'A-1', read_through: 9, archived_through: 9 }])
    void markInbox([{ issue_key: 'A-2', read_through: 8, archived_through: 8 }])
    expect(keys()).toEqual([])
    expect(calls).toHaveLength(1)
    calls.shift()!.answer({ rows: [row('A-2', 8)], events: [{ seq: 10 }] })
    await settle()
    expect(keys()).toEqual([])
    expect(calls.map((c) => c.body)).toEqual([{ marks: [{ issue_key: 'A-2', read_through: 8, archived_through: 8 }] }])
    calls.shift()!.answer({ rows: [], events: [{ seq: 11 }] })
    await settle()
    expect(keys()).toEqual([])
  })

  it('tells when a write fails and shows the rows the server has', async () => {
    const done = markInbox([{ issue_key: 'A-1', read_through: 9, archived_through: 9 }])
    calls.shift()!.answer({ error: { code: 'invalid', message: 'nope' } }, 400)
    await settle()
    calls.shift()!.answer({ rows: [row('A-1', 9), row('A-2', 8)] })
    expect(await done).toBe(false)
    await settle()
    expect(keys()).toEqual(['A-1', 'A-2'])
    expect(useToast.getState().toast?.message).toBe('nope')
  })
})

describe('inboxEvents', () => {
  it('fetches the rows again once after a burst of events that touch them', async () => {
    const calls = deferredFetch()
    startInbox(ME)
    calls.shift()!.answer({ rows: [] })
    await settle()
    vi.useFakeTimers()
    inboxEvents([mark(5)])
    inboxEvents([{ seq: 6, at: 6, actor: 'm_b', kind: KIND.commentCreated, issue_key: 'A-1', payload: { mentions: [ME] } }])
    vi.advanceTimersByTime(INBOX_REFETCH_MS)
    expect(calls.map((c) => c.url)).toEqual(['/api/me/inbox'])
  })

  it('does not fetch again for marks this tab already has the answer to', async () => {
    const calls = deferredFetch()
    startInbox(ME)
    calls.shift()!.answer({ rows: [row('A-1', 9)] })
    await settle()
    void markInbox([{ issue_key: 'A-1', read_through: 9, archived_through: 0 }])
    calls.shift()!.answer({ rows: [row('A-1', 9, { unread: false, read_through: 9 })], events: [{ seq: 10 }] })
    await settle()
    vi.useFakeTimers()
    inboxEvents([mark(10)])
    vi.advanceTimersByTime(INBOX_REFETCH_MS)
    expect(calls).toHaveLength(0)
  })
})
