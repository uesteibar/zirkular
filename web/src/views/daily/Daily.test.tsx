// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../../api'
import { applyEvents } from '../../replica/reducer'
import { useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../../replica/types'
import { dismissWaitingAsk, useWaitingAsk } from '../../replica/waiting'
import { useSession } from '../../session'
import { isoDay } from '../../ui/dueDate'
import { MY_PAGE } from '../../ui/state'
import { resetToasts } from '../../ui/toast'
import { lastToast } from '../../ui/toast.testkit'
import { deviceDisplay } from '../saved/device'
import type { PageDisplay } from '../saved/usePage'
import { Daily } from './Daily'

const today = isoDay(new Date())
const waiting: LogEvent = {
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ACME-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title: 'Order the parts', description: '', status: 'waiting', assignee_id: null, labels: [], rank: 'V', due_date: today },
}
/** What the server answers to the Done: the screen keeps showing it, as it would with the log. */
const done: LogEvent = { seq: 2, at: 2_000, actor: 'u1', kind: 'issue.updated', issue_key: 'ACME-1', payload: { status: { from: 'waiting', to: 'done' } } }
const written = { events: [done] }

const display: PageDisplay = { scope: MY_PAGE, settings: deviceDisplay(MY_PAGE), change: () => {}, doneOpen: false, doneAsked: false, canceledOpen: false }

let root: Root
let host: HTMLElement

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  // Reduced motion: a done row goes at once. The fold runs on a timer, and jsdom has no `animate`.
  window.matchMedia = (query: string) =>
    ({ matches: query.includes('reduced-motion'), addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList
  vi.spyOn(api, 'occurrences').mockResolvedValue({ occurrences: [] })
  const view = applyEvents(EMPTY_REPLICA, [waiting])
  useReplica.setState({ base: view, view, held: [], overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  resetToasts()
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() =>
    root.render(
      <MemoryRouter>
        <Daily issues={[view.issues['ACME-1']!]} display={display} upcoming={{ narrow: () => [] }} />
      </MemoryRouter>,
    ),
  )
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  dismissWaitingAsk()
  vi.restoreAllMocks()
})

const status = () => useReplica.getState().view.issues['ACME-1']!.status
const markDone = () => act(async () => host.querySelector<HTMLButtonElement>('.drow .ck')!.click())
const undo = () => act(async () => lastToast()!.undo!())

describe('the circle of a Waiting issue in the Daily layout', () => {
  it('Undo puts it back in its place in the column, not on top of it', async () => {
    const above = { ...waiting, seq: 2, issue_key: 'ACME-2', payload: { ...waiting.payload, number: 2, rank: 'K' } }
    const base = applyEvents(EMPTY_REPLICA, [waiting, above])
    useReplica.setState({ base, view: base })
    vi.spyOn(api, 'updateIssue').mockResolvedValue({ events: [{ ...done, seq: 3 }] })
    const move = vi.spyOn(api, 'moveIssue').mockResolvedValue({ events: [{ ...done, seq: 4 }] })
    await markDone()

    await undo()

    expect(move).toHaveBeenLastCalledWith('ACME-1', { status: 'waiting', after: 'ACME-2' })
  })

  it('marks it done, and Undo puts it back with no note asked or sent', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await markDone()
    expect(send).toHaveBeenLastCalledWith('ACME-1', { status: 'done' })

    await undo()

    expect(send).toHaveBeenLastCalledWith('ACME-1', { status: 'waiting' })
    expect(useWaitingAsk.getState().ask).toBeNull()
  })

  it('says a refused Undo in plain words and shows what the server holds', async () => {
    const send = vi.spyOn(api, 'updateIssue').mockResolvedValue(written)
    await markDone()
    send.mockRejectedValue(new ApiError(400, 'invalid', 'Moving to waiting needs a `note`'))

    await undo()

    expect(lastToast()?.message).toBe('Could not put ACME-1 back in Waiting. Move it there with a note.')
    expect(status()).toBe('done')
  })
})
