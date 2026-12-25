import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, SERVER_UNREACHABLE, UNREACHABLE } from '../../api'
import * as idb from '../../replica/idb'
import { useReplica } from '../../replica/store'
import type { LogEvent } from '../../replica/types'
import { REFRESH_MS, SLOT, type PulseAnswer } from './pulse'
import { clearPicks, forgetPulse, leavePulse, openPulse, pickPeriod, pulseEvents, showOnly, togglePick, usePulse } from './store'

const ME = 'u1'
const HOME = 'w1'
const LAB = 'w2'

const answer = (name: string) => ({ headline: { text: name, pieces: [] } }) as unknown as PulseAnswer
const shown = () => usePulse.getState().answer?.headline.text
const event = [{ seq: 1 }] as LogEvent[]

/** Every request the page made, to be answered by hand and in any order. */
let requests: { query: Record<string, string>; answer: (name: string) => Promise<unknown>; fail: (e: Error) => Promise<unknown> }[]
const asked = () => requests.map((r) => r.query)
const settle = () => vi.advanceTimersByTimeAsync(0)

beforeEach(() => {
  vi.useFakeTimers({ now: 1_000_000 })
  const kept = new Map<string, string>()
  vi.stubGlobal('localStorage', { getItem: (k: string) => kept.get(k) ?? null, setItem: (k: string, v: string) => void kept.set(k, v) })
  requests = []
  vi.spyOn(api, 'pulse').mockImplementation(
    (query) =>
      new Promise((resolve, reject) => {
        requests.push({ query, answer: (name) => (resolve(answer(name)), settle()), fail: (e) => (reject(e), settle()) })
      }),
  )
  vi.spyOn(idb, 'loadPulse').mockResolvedValue(null)
  vi.spyOn(idb, 'savePulse').mockResolvedValue()
  const view = { ...useReplica.getInitialState().view, projects: { p1: {}, p2: {} }, members: { m1: {}, m2: {} } }
  useReplica.setState({ view: view as unknown as ReturnType<typeof useReplica.getState>['view'] })
})

afterEach(() => {
  forgetPulse()
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('the answer', () => {
  it('starts from the saved one, and the server replaces it', async () => {
    vi.mocked(idb.loadPulse).mockResolvedValue(answer('saved'))
    openPulse(ME, HOME)
    await settle()
    expect(shown()).toBe('saved')
    await requests[0]!.answer('fresh')
    expect(shown()).toBe('fresh')
    expect(idb.savePulse).toHaveBeenCalledWith(expect.objectContaining({ owner: ME, workspace: HOME, answer: answer('fresh') }))
  })

  it('is not replaced by a saved one that was slow to read', async () => {
    let read = (_: PulseAnswer) => {}
    vi.mocked(idb.loadPulse).mockReturnValue(new Promise((resolve) => (read = resolve)))
    openPulse(ME, HOME)
    await requests[0]!.answer('fresh')
    read(answer('saved'))
    await settle()
    expect(shown()).toBe('fresh')
  })

  it('stays while the next one is on its way, and an older one that arrives late is dropped', async () => {
    openPulse(ME, HOME)
    await requests[0]!.answer('everything')
    togglePick(SLOT.projects, 'p1')
    togglePick(SLOT.projects, 'p2')
    expect(shown()).toBe('everything')
    await requests[2]!.answer('two projects')
    await requests[1]!.answer('one project')
    expect(shown()).toBe('two projects')
  })

  it('is not shown or saved after signing out', async () => {
    openPulse(ME, HOME)
    forgetPulse()
    await requests[0]!.answer('mine')
    expect(shown()).toBeUndefined()
    expect(idb.savePulse).not.toHaveBeenCalled()
  })

  it('is still there when the page opens again, and not in another workspace', async () => {
    openPulse(ME, HOME)
    await requests[0]!.answer('home')
    leavePulse()
    openPulse(ME, HOME)
    expect(shown()).toBe('home')
    leavePulse()
    openPulse(ME, LAB)
    expect(shown()).toBeUndefined()
  })
})

describe('the picks', () => {
  it('change at once, and each change asks for them', () => {
    openPulse(ME, HOME)
    togglePick(SLOT.projects, 'p1')
    togglePick(SLOT.members, 'm1')
    togglePick(SLOT.members, 'm2')
    pickPeriod('7d')
    expect(usePulse.getState().picks).toEqual({ period: '7d', projects: ['p1'], members: ['m1', 'm2'] })
    expect(asked().at(-1)).toMatchObject({ since: '7d', projects: 'p1', members: 'm1,m2' })
    clearPicks(SLOT.members)
    expect(asked().at(-1)).not.toHaveProperty('members')
  })

  it('are kept for each workspace', () => {
    openPulse(ME, HOME)
    togglePick(SLOT.projects, 'p1')
    leavePulse()
    openPulse(ME, LAB)
    expect(usePulse.getState().picks.projects).toEqual([])
    leavePulse()
    openPulse(ME, HOME)
    expect(usePulse.getState().picks.projects).toEqual(['p1'])
  })

  it('show one member by name and everyone again, also when a member that is gone was picked', () => {
    openPulse(ME, HOME)
    togglePick(SLOT.members, 'gone')
    showOnly('m1')
    expect(usePulse.getState().picks.members).toEqual(['m1'])
    togglePick(SLOT.members, 'gone')
    showOnly('m1')
    expect(usePulse.getState().picks.members).toEqual([])
  })
})

describe('new events', () => {
  it('refresh the page at most every five seconds, and the last one is not missed', async () => {
    openPulse(ME, HOME)
    await requests[0]!.answer('first')
    pulseEvents(event)
    pulseEvents(event)
    await vi.advanceTimersByTimeAsync(REFRESH_MS - 1)
    expect(requests).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(requests).toHaveLength(2)
    await requests[1]!.answer('second')
    await vi.advanceTimersByTimeAsync(REFRESH_MS)
    expect(requests).toHaveLength(2)
    pulseEvents(event)
    await settle()
    expect(requests).toHaveLength(3)
  })

  it('wait for a slow answer instead of throwing it away', async () => {
    openPulse(ME, HOME)
    await vi.advanceTimersByTimeAsync(REFRESH_MS * 2)
    pulseEvents(event)
    await settle()
    expect(requests).toHaveLength(1)
    await requests[0]!.answer('slow')
    expect(shown()).toBe('slow')
    expect(requests).toHaveLength(2)
  })

  it('do nothing once the page is closed', async () => {
    openPulse(ME, HOME)
    await requests[0]!.answer('first')
    pulseEvents(event)
    leavePulse()
    await vi.advanceTimersByTimeAsync(REFRESH_MS)
    expect(requests).toHaveLength(1)
  })
})

describe('a request that fails', () => {
  it.each([
    ['no network', new ApiError(0, UNREACHABLE, SERVER_UNREACHABLE), true],
    ['a proxy without its server', new ApiError(502, 'unknown', 'Bad Gateway'), true],
    ['a refusal', new ApiError(404, 'not_found', 'No such project'), false],
  ])('keeps the page, and says it is offline only when the server was not reached: %s', async (_, error, offline) => {
    openPulse(ME, HOME)
    await requests[0]!.answer('before')
    togglePick(SLOT.projects, 'p1')
    await requests[1]!.fail(error)
    expect(shown()).toBe('before')
    expect(usePulse.getState().offline).toBe(offline)
    togglePick(SLOT.projects, 'p1')
    await requests[2]!.answer('after')
    expect(usePulse.getState()).toMatchObject({ offline: false, failed: false })
  })
})
