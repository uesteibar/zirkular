import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, SERVER_UNREACHABLE } from './api'
import { memoryIndexedDB } from './replica/memoryIdb.testkit'
import type { AgentRequest } from './replica/types'
import { sessionLost, useSession } from './session'
import { useWorkspaces } from './shell/workspaces'
import { recalledDraft, rememberDraft } from './views/decision/draft'
import { commentDraft } from './views/unsent'
import { usePulse } from './views/pulse/store'

const unai = { id: 'm_1', kind: 'human', name: 'Unai Esteibar', short: 'Unai', avatar: 'UE' }

function reply(status: number, body?: unknown): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), { status })
}

describe('session store', () => {
  beforeEach(() => {
    useSession.setState({ status: 'loading', member: null, busy: false, error: null })
  })
  afterEach(() => vi.unstubAllGlobals())

  it('boots signed in when /api/me answers', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(reply(200, unai)))
    await useSession.getState().boot()
    expect(useSession.getState()).toMatchObject({ status: 'signed-in', member: unai })
  })

  it('boots signed out, without an error, on 401', async () => {
    const error = { error: { code: 'unauthenticated', message: 'not signed in' } }
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(reply(401, error)))
    await useSession.getState().boot()
    expect(useSession.getState()).toMatchObject({ status: 'signed-out', member: null, error: null })
  })

  it('shows the server message when the login is refused', async () => {
    const error = { error: { code: 'unauthenticated', message: 'wrong email or password' } }
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(reply(401, error)))
    await useSession.getState().login('unai@example.com', 'nope')
    expect(useSession.getState()).toMatchObject({
      status: 'loading',
      busy: false,
      error: 'wrong email or password',
    })
  })

  it('signs in on a good login and out on logout', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce(reply(200, unai)).mockResolvedValueOnce(reply(204))
    vi.stubGlobal('fetch', fetchMock)
    await useSession.getState().login('unai@example.com', 'right')
    expect(useSession.getState()).toMatchObject({ status: 'signed-in', member: unai })

    await useSession.getState().logout()
    expect(useSession.getState()).toMatchObject({ status: 'signed-out', member: null })
  })
  it.each([
    ['signing out', () => useSession.getState().logout()],
    ['losing the session', () => sessionLost()],
  ])('leaves nothing of the Pulse after %s', async (_, leave) => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(reply(204)))
    usePulse.setState({ owner: 'm_1', workspace: 'w_1', answer: {} as never })
    await leave()
    expect(usePulse.getState()).toMatchObject({ owner: '', workspace: '', answer: null })
  })
})

const home = { id: 'w_1', slug: 'home', name: 'Home', role: 'owner', owners: ['m_1'] }
const me = { ...unai, workspaces: [home] }

type Answer = () => Response | Promise<Response>
const noLine: Answer = () => Promise.reject(new TypeError('Failed to fetch'))
const answers = (status: number, body?: unknown): Answer => () => reply(status, body)
const expired = answers(401, { error: { code: 'unauthenticated', message: 'not signed in' } })
const ME = '/api/me'
const LOGIN = '/api/login'
const LOGOUT = '/api/logout'
/** Longer than the longest wait between two tries. */
const A_WHILE_MS = 20_000

describe('opening without the server', () => {
  let server: Record<string, Answer>
  let asked: string[]
  let kept: Map<string, unknown>
  let line: EventTarget & { location: { reload: ReturnType<typeof vi.fn> } }

  /** A page load: the memory is new, the device's storage is not. */
  async function load(now: Record<string, Answer>) {
    server = now
    asked = []
    useSession.setState({ status: 'loading', member: null, busy: false, error: null })
    useWorkspaces.setState({ list: [], open: null, former: {} })
    await useSession.getState().boot()
    await settle()
  }
  const settle = () => vi.advanceTimersByTimeAsync(0)
  const later = () => vi.advanceTimersByTimeAsync(A_WHILE_MS)
  const session = () => useSession.getState()

  beforeEach(() => {
    vi.useFakeTimers()
    const db = memoryIndexedDB()
    kept = db.kv
    const storage = new Map<string, string>()
    line = Object.assign(new EventTarget(), { location: { reload: vi.fn() } })
    vi.stubGlobal('window', line)
    vi.stubGlobal('indexedDB', db.indexedDB)
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => storage.get(k) ?? null,
      setItem: (k: string, v: string) => void storage.set(k, v),
      removeItem: (k: string) => void storage.delete(k),
      key: (i: number) => [...storage.keys()][i] ?? null,
      get length() {
        return storage.size
      },
    })
    vi.stubGlobal('fetch', async (path: string) => {
      asked.push(path)
      return (server[path] ?? noLine)()
    })
  })
  afterEach(async () => {
    sessionLost()
    await settle()
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it.each([
    ['there is no network', noLine],
    ['a proxy answers 502', answers(502)],
    ['the server fails', answers(500)],
  ])('opens as the last member when %s', async (_, down) => {
    await load({ [ME]: answers(200, me) })
    await load({ [ME]: down })
    expect(session()).toMatchObject({ status: 'signed-in', member: unai, error: null })
    expect(useWorkspaces.getState().list).toEqual([home])
  })

  it('says the server cannot be reached when nothing is kept, and tries again by itself', async () => {
    await load({})
    expect(session().status).toBe('unreachable')
    server = { [ME]: answers(200, me) }
    await later()
    expect(session()).toMatchObject({ status: 'signed-in', member: unai })
  })

  it('tries at once when the browser says the line is back', async () => {
    await load({})
    server = { [ME]: answers(200, me) }
    line.dispatchEvent(new Event('online'))
    await settle()
    expect(session().status).toBe('signed-in')
  })

  it('takes what the server says once it answers', async () => {
    await load({ [ME]: answers(200, me) })
    await load({})
    server = { [ME]: answers(200, { ...me, name: 'Unai E.' }) }
    await later()
    expect(session().member?.name).toBe('Unai E.')
  })

  it('signs out and forgets when the server later answers 401', async () => {
    await load({ [ME]: answers(200, me) })
    await load({})
    server = { [ME]: expired }
    await later()
    expect(session().status).toBe('signed-out')
    await load({})
    expect(session().status).toBe('unreachable')
  })

  it('forgets what it kept on a 401 at the start', async () => {
    await load({ [ME]: answers(200, me) })
    await load({ [ME]: expired })
    await load({})
    expect(session().status).toBe('unreachable')
  })

  it('shows one member nothing of another: what was kept goes, and the page starts again', async () => {
    await load({ [ME]: answers(200, me) })
    kept.set('replica:w_1', { owner: unai.id })
    await load({})
    server = { [ME]: answers(200, { ...me, id: 'm_2', name: 'Ana' }) }
    await later()
    expect(line.location.reload).toHaveBeenCalledOnce()
    expect(session().member?.id).not.toBe('m_2')
    expect([...kept.keys()]).toEqual([])
  })

  it('tells the sign-in form that the server cannot be reached, not that a write failed', async () => {
    await load({ [ME]: expired })
    await session().login('unai@example.test', 'pw')
    expect(session().error).toBe(SERVER_UNREACHABLE)
  })

  describe('drafts that did not reach the server', () => {
    const file = { id: 'a_1', issue_key: 'ACM-1', name: 'plan.pdf', size: 4, type: 'application/pdf', sha256: 'x', by: unai.id, at: 1 }
    const typed = { body: 'Half a thought', files: [{ file, inline: false }], reply: null }
    const answer = { values: {}, words: 'Yes, ship it' }
    const request = { id: 'r1', blocks: [] } as unknown as AgentRequest
    const keep = () => {
      commentDraft('ACM-1').write(typed)
      rememberDraft(request.id, answer)
    }

    it.each([
      ['the line is lost', noLine],
      ['a proxy answers 502', answers(502)],
      ['the server fails', answers(503, { error: { code: 'unavailable', message: 'restarting' } })],
    ])('stay when %s, and when the server is back', async (_, down) => {
      await load({ [ME]: answers(200, me) })
      await load({})
      keep()
      server = { [ME]: down }
      await later()
      await expect(api.comment('ACM-1', typed.body, [])).rejects.toThrow()
      server = { [ME]: answers(200, me) }
      await later()
      expect(session().status).toBe('signed-in')
      expect(commentDraft('ACM-1').read()).toMatchObject(typed)
      expect(recalledDraft(request)).toEqual(answer)
    })

    it.each([
      ['the session ends', () => sessionLost()],
      ['signing out', () => session().logout()],
    ])('go when %s', async (_, leave) => {
      await load({ [ME]: answers(200, me) })
      keep()
      await leave()
      await settle()
      expect([...Array(localStorage.length).keys()].map((i) => localStorage.key(i)).filter((k) => k?.startsWith('zk-draft:'))).toEqual([])
      expect(recalledDraft(request)).not.toEqual(answer)
    })

    it('deletes the files a draft holds before it signs out, and does not wait for that', async () => {
      await load({ [ME]: answers(200, me) })
      keep()
      asked.length = 0
      server = { '/api/files/a_1': () => new Promise(() => {}), [LOGOUT]: answers(204) }
      await session().logout()
      expect(asked.slice(0, 2)).toEqual(['/api/files/a_1', LOGOUT])
      expect(session().status).toBe('signed-out')
    })
  })

  describe('signing out', () => {
    async function signOutOffline() {
      await load({ [ME]: answers(200, me) })
      kept.set('replica:w_1', { owner: unai.id })
      server = {}
      await session().logout()
      await settle()
    }

    it('clears the device at once, and a later load stays signed out', async () => {
      await signOutOffline()
      expect(session().status).toBe('signed-out')
      expect([...kept.keys()]).toEqual([])
      await load({})
      expect(session().status).toBe('signed-out')
      expect(asked).not.toContain(ME)
    })

    it('sends the logout before anything else once the server can be reached, and never asks who is signed in', async () => {
      await signOutOffline()
      await load({ [ME]: answers(200, me), [LOGOUT]: answers(204) })
      await later()
      expect(asked).toEqual([LOGOUT])
      expect(session().status).toBe('signed-out')
    })

    it('sends the logout from the page that is open when the line is back, and only until it is heard', async () => {
      await signOutOffline()
      asked = []
      server = { [LOGOUT]: answers(204) }
      await later()
      await later()
      expect(asked).toEqual([LOGOUT])
      await load({ [ME]: expired })
      expect(asked).toEqual([ME])
    })

    it('a new sign-in sends the old logout first, and clears the mark', async () => {
      await signOutOffline()
      asked = []
      server = { [LOGOUT]: answers(204), [LOGIN]: answers(200, me) }
      await session().login('unai@example.test', 'pw')
      await settle()
      expect(asked).toEqual([LOGOUT, LOGIN])
      await load({ [ME]: answers(200, me) })
      expect(session().status).toBe('signed-in')
    })

    it('drops an answer about who is signed in that was asked for before', async () => {
      await load({ [ME]: answers(200, me) })
      await load({})
      let arrive!: (r: Response) => void
      server = { [ME]: () => new Promise((r) => (arrive = r)), [LOGOUT]: answers(204) }
      await later()
      await session().logout()
      arrive(reply(200, me))
      await settle()
      expect(session().status).toBe('signed-out')
      expect([...kept.keys()]).toEqual([])
    })

    it('in another tab signs this one out too', async () => {
      await load({ [ME]: answers(200, me) })
      localStorage.setItem('zk-sign-out-pending', '1')
      line.dispatchEvent(Object.assign(new Event('storage'), { key: 'zk-sign-out-pending', newValue: '1' }))
      await settle()
      expect(session().status).toBe('signed-out')
      expect([...kept.keys()]).toEqual([])
    })
  })
})
