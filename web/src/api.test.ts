import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, isUnreachable, OFFLINE_WRITE_REASON, SERVER_UNREACHABLE } from './api'
import { inWorkspace, setCurrentWorkspace } from './shell/workspace'

const draft = { values: { free_text: { type: 'free_text' as const, text: 'Because' } } }

function sent() {
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ events: [] }), { status: 200 }))
  vi.stubGlobal('fetch', fetch)
  return fetch
}

describe('api.answer', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('asks the server to hold the answer with ?hold=1, the body the same as a direct answer', async () => {
    const fetch = sent()
    await api.answer('r 1', draft, { hold: true })
    const [path, init] = fetch.mock.calls[0]!
    expect(path).toBe('/api/requests/r%201/answer?hold=1')
    expect(JSON.parse(init.body)).toEqual(draft)
  })

  it('without hold, the answer is the direct one, with no query', async () => {
    const fetch = sent()
    await api.answer('r1', draft)
    const [path, init] = fetch.mock.calls[0]!
    expect(path).toBe('/api/requests/r1/answer')
    expect(JSON.parse(init.body)).toEqual(draft)
  })
})

describe('api.comment', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('sends its key in the Idempotency-Key header, beside the content type, and not in the body', async () => {
    const fetch = sent()
    await api.comment('ZIR-1', 'Once', [], undefined, 'k1')
    const [, init] = fetch.mock.calls[0]!
    expect(init.headers).toEqual({ 'Content-Type': 'application/json', 'Idempotency-Key': 'k1' })
    expect(JSON.parse(init.body)).toEqual({ body: 'Once' })
  })
})

describe('recurrences', () => {
  afterEach(() => vi.unstubAllGlobals())
  const answer = (body: string, status = 200) => vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(body, { status })))

  it('a write that answers only the recurrence still says which events it wrote: none', async () => {
    answer(JSON.stringify({ recurrence: { id: 'rec1' } }), 201)
    expect(await api.createRecurrence('p1', { text: 'every day', title: 'Water the plants' })).toEqual({ recurrence: { id: 'rec1' }, events: [] })
  })

  it('a delete answered with an empty 200 resolves', async () => {
    answer('')
    await expect(api.deleteRecurrence('rec1')).resolves.toBeUndefined()
  })

  it('asks for the upcoming periods of a range of days, of one project when given', async () => {
    const fetch = vi.fn().mockImplementation(async () => new Response(JSON.stringify({ occurrences: [] }), { status: 200 }))
    vi.stubGlobal('fetch', fetch)
    await api.occurrences('2026-12-21', '2027-01-31')
    await api.occurrences('2026-12-21', '2026-12-27', 'p 1')
    expect(fetch.mock.calls.map((c) => c[0])).toEqual([
      '/api/occurrences?from=2026-12-21&to=2027-01-31',
      '/api/occurrences?from=2026-12-21&to=2026-12-27&project=p+1',
    ])
  })
})

describe('the workspace on screen', () => {
  beforeEach(() => setCurrentWorkspace('home'))
  afterEach(() => {
    setCurrentWorkspace('')
    vi.unstubAllGlobals()
  })
  const pathOf = async (call: () => Promise<unknown>) => {
    const fetch = vi.fn().mockImplementation(async () => new Response('{}', { status: 200 }))
    vi.stubGlobal('fetch', fetch)
    await call()
    return fetch.mock.calls[0]![0] as string
  }

  // The same key can be in two workspaces, and a new thing has to go into one: the server refuses these without it.
  it.each<[string, () => Promise<unknown>]>([
    ['the snapshot', () => api.snapshot()],
    ['the Inbox', () => api.inbox()],
    ['Inbox marks', () => api.markInbox([])],
    ['an issue', () => api.issue('ZIR-1')],
    ['a change of an issue', () => api.updateIssue('ZIR-1', { title: 'New' })],
    ['a new issue', () => api.createIssue({ project_id: 'p1', title: 'New' })],
    ['a move', () => api.moveIssue('ZIR-1', { status: 'done' })],
    ['a comment', () => api.comment('ZIR-1', 'Hi')],
    ['a delete', () => api.deleteIssue('ZIR-1')],
    ['a restore', () => api.restoreIssue('ZIR-1')],
    ['a pause', () => api.pause('ZIR-1')],
    ['a resume', () => api.resume('ZIR-1')],
    ['a release', () => api.releaseClaim('ZIR-1')],
    ['a new project', () => api.createProject({ name: 'App', key: 'APP' })],
    ['a new label', () => api.createLabel('bug')],
    ['an invite', () => api.createInvite()],
    ['a connect code', () => api.createConnectCode()],
    ['upcoming periods', () => api.occurrences('2026-12-21', '2026-12-27')],
  ])('is named by %s', async (_, call) => {
    expect(new URL(await pathOf(call), 'http://zirkular.test').searchParams.getAll('workspace')).toEqual(['home'])
  })

  it('is the one a waiting write was made in, not the one on screen when it goes out', async () => {
    setCurrentWorkspace('lab')
    expect(await pathOf(() => inWorkspace('home', () => api.restoreIssue('ZIR-1')))).toBe('/api/issues/ZIR-1/restore?workspace=home')
  })
})

describe('a request the server never answers', () => {
  afterEach(() => vi.unstubAllGlobals())

  const noLine = () => Promise.reject(new TypeError('Failed to fetch'))
  const gateway = async () => new Response('<h1>bad gateway</h1>', { status: 502 })
  const failure = (request: Promise<unknown>) => request.then(() => null).catch((e: unknown) => e)

  it.each([
    ['there is no network', noLine],
    ['a proxy answers 502', gateway],
    ['a proxy answers 503', async () => new Response(null, { status: 503 })],
    ['a proxy answers 504', async () => new Response(null, { status: 504 })],
  ])('tells a write it is offline, in the words of the Android app, when %s', async (_, fetch) => {
    vi.stubGlobal('fetch', fetch)
    const e = await failure(api.pause('ZIR-1'))
    expect(e).toMatchObject({ message: OFFLINE_WRITE_REASON })
    expect(isUnreachable(e)).toBe(true)
  })

  it('tells a read that the server cannot be reached', async () => {
    vi.stubGlobal('fetch', noLine)
    expect(await failure(api.snapshot())).toMatchObject({ message: SERVER_UNREACHABLE })
  })

  it('tells the same when the line drops while the answer is read', async () => {
    vi.stubGlobal('fetch', async () => ({ ok: true, status: 200, json: noLine }))
    expect(await failure(api.pause('ZIR-1'))).toMatchObject({ message: OFFLINE_WRITE_REASON })
  })

  it('keeps what the server itself says, whatever the status', async () => {
    const error = { error: { code: 'unavailable', message: 'the database is busy' } }
    vi.stubGlobal('fetch', async () => new Response(JSON.stringify(error), { status: 503 }))
    const e = await failure(api.pause('ZIR-1'))
    expect(e).toMatchObject({ message: 'the database is busy', status: 503 })
    expect(isUnreachable(e)).toBe(false)
  })

  it('leaves a cancelled request cancelled', async () => {
    const abort = new DOMException('The operation was aborted', 'AbortError')
    vi.stubGlobal('fetch', () => Promise.reject(abort))
    expect(await failure(api.previewRecurrence({ text: 'every day' }, new AbortController().signal))).toBe(abort)
  })

  it('says the same of an upload', async () => {
    class Dead {
      upload = {}
      onerror = () => {}
      open() {}
      setRequestHeader() {}
      send() {
        queueMicrotask(() => this.onerror())
      }
    }
    vi.stubGlobal('XMLHttpRequest', Dead)
    expect(await failure(api.uploadFile('ZIR-1', new File(['x'], 'a.txt')))).toMatchObject({ message: OFFLINE_WRITE_REASON })
  })
})

describe('the key of a create', () => {
  afterEach(() => vi.unstubAllGlobals())
  const creates: [string, (key?: string) => Promise<unknown>][] = [
    ['an issue', (key) => api.createIssue({ project_id: 'p1', title: 'New' }, key)],
    ['a recurring issue', (key) => api.createRecurrence('p1', { text: 'every day', title: 'New' }, key)],
    ['an epic', (key) => api.createEpic('p1', { name: 'New' }, key)],
  ]

  it.each(creates)('%s goes out with the key given, else with one of its own (law 40)', async (_, create) => {
    const fetch = vi.fn().mockImplementation(async () => new Response('{}', { status: 201 }))
    vi.stubGlobal('fetch', fetch)
    await create('k1')
    await create()
    await create()
    const [given, own, another] = fetch.mock.calls.map((c) => (c[1].headers as Record<string, string>)['Idempotency-Key'])
    expect(given).toBe('k1')
    expect(own).toEqual(expect.any(String))
    expect(another).not.toBe(own)
  })

  it('an upload has one of its own for each call, so that only a resend of it writes nothing', async () => {
    const keys: string[] = []
    class Dead {
      upload = {}
      onerror = () => {}
      open() {}
      setRequestHeader(name: string, value: string) {
        if (name === 'Idempotency-Key') keys.push(value)
      }
      send() {
        queueMicrotask(() => this.onerror())
      }
    }
    vi.stubGlobal('XMLHttpRequest', Dead)
    const file = new File(['x'], 'a.txt')
    await Promise.allSettled([api.uploadFile('ZIR-1', file), api.uploadFile('ZIR-1', file)])
    expect(new Set(keys).size).toBe(2)
  })
})
