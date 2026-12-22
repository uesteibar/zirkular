import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { sessionLost, useSession } from './session'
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
