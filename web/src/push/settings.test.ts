import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Notifications } from '../api'
import { receiveEvents } from '../replica/store'
import type { LogEvent } from '../replica/types'
import { followNotificationSettings, loadNotificationSettings, resetNotificationSettings, saveNotificationSettings, useNotificationSettings } from './settings'

const SERVER: Notifications = {
  requests: true,
  mentions: true,
  replies: true,
  due: true,
  quiet: { enabled: false, from: '22:00', to: '08:00', weekend: false, tz: 'Europe/Madrid' },
}
const ZONE = 'America/Lima'

type Answer = { status: number; body: unknown }
/** A server that keeps the settings, merges each PATCH like the real one, and answers when the test lets it. */
function server(opts: { refuse?: string; gate?: boolean; holds?: Notifications } = {}) {
  let held = structuredClone(opts.holds ?? SERVER)
  const sent: unknown[] = []
  const gates: (() => void)[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (_path: string, init?: RequestInit): Promise<Response> => {
      const answer = (a: Answer) => new Response(JSON.stringify(a.body), { status: a.status })
      if (init?.method !== 'PATCH') return answer({ status: 200, body: held })
      const change = JSON.parse(String(init.body))
      sent.push(change)
      if (opts.gate) await new Promise<void>((go) => gates.push(go))
      if (opts.refuse) return answer({ status: 400, body: { error: { code: 'invalid', message: opts.refuse } } })
      const { quiet, ...rest } = change
      held = { ...held, ...rest, quiet: { ...held.quiet, ...quiet } }
      return answer({ status: 200, body: held })
    }),
  )
  return { sent, release: () => gates.shift()?.() }
}
const settings = () => useNotificationSettings.getState().settings
const problem = () => useNotificationSettings.getState().saveProblem
const flush = () => new Promise((r) => setTimeout(r, 0))

beforeEach(() => resetNotificationSettings())
afterEach(() => vi.unstubAllGlobals())

describe('notification settings', () => {
  it('loads what the server holds', async () => {
    server()
    await loadNotificationSettings()
    expect(settings()).toEqual(SERVER)
  })

  it('shows a change at once, before the server answers, and keeps the server answer after', async () => {
    const s = server({ gate: true })
    await loadNotificationSettings()
    const saving = saveNotificationSettings({ mentions: false }, ZONE)
    expect(settings()!.mentions).toBe(false)
    s.release()
    await saving
    expect(settings()!.mentions).toBe(false)
    expect(settings()!.quiet.tz).toBe(ZONE)
  })

  it('sends the time zone of the browser with each save, and only the keys that changed', async () => {
    const s = server()
    await loadNotificationSettings()
    await saveNotificationSettings({ quiet: { from: '23:30' } }, ZONE)
    await saveNotificationSettings({ replies: false }, ZONE)
    expect(s.sent).toEqual([{ quiet: { from: '23:30', tz: ZONE } }, { replies: false, quiet: { tz: ZONE } }])
  })

  it('takes the zone from the browser when none is given', async () => {
    const s = server()
    await loadNotificationSettings()
    await saveNotificationSettings({ requests: false })
    expect(s.sent[0]).toEqual({ requests: false, quiet: { tz: Intl.DateTimeFormat().resolvedOptions().timeZone } })
  })

  it('puts the value back and says what the server said when it refuses', async () => {
    server({ refuse: 'quiet.to is "25:00": a time is HH:MM' })
    await loadNotificationSettings()
    await saveNotificationSettings({ quiet: { enabled: true, to: '25:00' } }, ZONE)
    expect(settings()!.quiet).toEqual(SERVER.quiet)
    expect(problem()).toBe('quiet.to is "25:00": a time is HH:MM')
  })

  it('on a server from before reminders, takes Due times back and says why', async () => {
    const { due: _, ...old } = SERVER
    const why = 'unknown field `due`, expected one of `requests`, `mentions`, `replies`, `quiet`'
    server({ holds: old, refuse: why })
    await loadNotificationSettings()
    await saveNotificationSettings({ due: false }, ZONE)
    // Nothing held for it, which the switch reads as on.
    expect(settings()!.due).toBeUndefined()
    expect(problem()).toBe(why)
  })

  it('clears the error line with the next change', async () => {
    server({ refuse: 'nope' })
    await loadNotificationSettings()
    await saveNotificationSettings({ replies: false }, ZONE)
    expect(problem()).toBe('nope')
    server()
    await saveNotificationSettings({ replies: false }, ZONE)
    expect(problem()).toBeNull()
  })

  it('keeps two quick changes showing while both are on their way', async () => {
    const s = server({ gate: true })
    await loadNotificationSettings()
    const first = saveNotificationSettings({ requests: false }, ZONE)
    const second = saveNotificationSettings({ mentions: false }, ZONE)
    s.release()
    await first
    expect(settings()).toMatchObject({ requests: false, mentions: false })
    s.release()
    await second
    expect(settings()).toMatchObject({ requests: false, mentions: false })
  })

  it('says so when the settings cannot load', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ error: { code: 'x', message: 'Server unreachable' } }), { status: 500 })))
    await loadNotificationSettings()
    expect(settings()).toBeNull()
    expect(useNotificationSettings.getState().problem).toBe('Server unreachable')
  })
})

describe('following the log', () => {
  const event = (payload: Notifications): LogEvent =>
    ({ seq: 1, kind: 'notifications.updated', actor: 'm_me', at: 1, payload, issue_key: null }) as unknown as LogEvent

  it('takes the settings another tab saved', async () => {
    server()
    await loadNotificationSettings()
    const off = followNotificationSettings()
    receiveEvents([event({ ...SERVER, replies: false })])
    off()
    expect(settings()!.replies).toBe(false)
  })

  it('does not move what a save of this tab is still showing', async () => {
    const s = server({ gate: true })
    await loadNotificationSettings()
    const off = followNotificationSettings()
    const saving = saveNotificationSettings({ mentions: false }, ZONE)
    receiveEvents([event({ ...SERVER, replies: false })])
    expect(settings()!.mentions).toBe(false)
    s.release()
    await saving
    await flush()
    off()
    expect(settings()).toMatchObject({ mentions: false })
  })

  it('stops following when asked', async () => {
    server()
    await loadNotificationSettings()
    followNotificationSettings()()
    receiveEvents([event({ ...SERVER, replies: false })])
    expect(settings()!.replies).toBe(true)
  })
})
