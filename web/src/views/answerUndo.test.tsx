// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../api'
import { reopenRequest } from '../replica/actions'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { setCurrentWorkspace } from '../shell/workspace'
import { pressToast, resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { Decisions } from './Decisions'
import { forgetDrafts, initialDraft, recalledDraft } from './decision/draft'
import { ReqCard } from './requests'

vi.mock('../ui/state', async (original) => ({ ...(await original<object>()), isMobile: () => false, usePhone: () => false, reducedMotion: () => true }))

const created = (seq: number, number: number): LogEvent => ({
  seq,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: `ACM-${number}`,
  payload: { project_id: 'p1', number, epic_id: null, title: `Issue ${number}`, description: '', status: 'todo', assignee_id: null, labels: [], rank: `V${number}` },
})
const BLOCKS = [
  { type: 'choice', id: 'plan', options: [{ id: '1', label: 'Alpha' }, { id: '2', label: 'Beta' }] },
  { type: 'number', id: 'budget', min: 0, max: 100, step: 10, suggested: 50 },
  { type: 'free_text', id: 'why' },
]
const asked = (seq: number, id: string, issue_key: string): LogEvent => ({ seq, at: 2_000 + seq, actor: 'a1', kind: 'request.created', issue_key, payload: { id, to: 'u1', title: `Which ${id}?`, blocks: BLOCKS } })
const closed = (seq: number, kind: string, id: string, payload: object = {}): LogEvent => ({ seq, at: 9_000, actor: 'u1', kind, issue_key: 'ACM-1', payload: { id, ...payload } })
const answeredInLog = (seq: number, id: string) => closed(seq, 'request.answered', id, { values: { why: { type: 'free_text', text: 'Because' } } })

const soon = () => new Promise((resolve) => setTimeout(resolve))

let root: Root
let host: HTMLElement
const mount = (node: React.ReactNode, at = '/') =>
  act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(<MemoryRouter initialEntries={[at]}>{node}</MemoryRouter>)
  })
const unmount = () => act(async () => (root.unmount(), host.remove()))
const inbox = () =>
  mount(
    <Routes>
      <Route path="/acme/decisions/:id?" element={<Decisions />} />
    </Routes>,
    '/acme/decisions/r1',
  )

const request = (id: string) => useReplica.getState().view.requests[id]!
const kept = (id: string) => recalledDraft(request(id))
const button = (label: string) => [...host.querySelectorAll<HTMLElement>('button, [role="button"]')].filter((b) => b.textContent!.trim() === label)
const click = (el: HTMLElement | undefined) => act(async () => el!.click())
const editor = () => host.querySelector<HTMLElement & { editor: import('@tiptap/core').Editor }>('.rq-field.big .ProseMirror')!.editor
const written = () => host.querySelector('.rq-field.big')?.textContent
const picked = () => [...host.querySelectorAll('.rq-block.choice [aria-checked="true"]')].map((o) => o.textContent)
const write = (text: string) => act(async () => void editor().commands.insertContent(text))
const send = async () => {
  await click(host.querySelector<HTMLElement>('.rq-d-actions .btn.primary')!)
  await act(soon)
}
/** Picks an option, writes a text and sends it, as a person does on the open request. */
const answer = async (option = 'Beta', text = 'Because') => {
  await click([...host.querySelectorAll<HTMLElement>('.rq-block.choice [role="radio"]')].find((o) => o.textContent!.includes(option)))
  await write(text)
  await send()
}
/** The line answered folds away before the next one is the only one open. */
const oneFormOpen = () => vi.waitFor(() => expect(host.querySelectorAll('.rq-field.big')).toHaveLength(1))

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  Element.prototype.scrollIntoView = () => {}
  const base = applyEvents(EMPTY_REPLICA, [created(1, 1), created(2, 2), asked(3, 'r1', 'ACM-1'), asked(4, 'r2', 'ACM-2')])
  useReplica.setState({ base, view: base, overlays: [], held: [], phase: 'ready', live: true, caughtUp: true })
  useSession.setState({ member: { id: 'u1' } as Member })
  resetToasts()
  forgetDrafts()
  setCurrentWorkspace('acme')
  // As over a network: what the screen does with the answer is over by the time the server has it.
  vi.spyOn(api, 'answer').mockImplementation(async () => (await soon(), { events: [], held_until: 8_000 }))
})
afterEach(async () => {
  await unmount()
  await new Promise((resolve) => requestAnimationFrame(resolve))
  vi.restoreAllMocks()
})

describe('Undo of an answer', () => {
  const takenBack = () => vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [] } as never)

  it('on the receipt, with the next request open, brings the request back as it was sent, ready to send', async () => {
    takenBack()
    await inbox()
    await answer()
    expect(request('r1').state).toBe('answered')
    expect(host.querySelector('.rq-title')?.textContent).toBe('Which r2?')
    await click(button('Undo')[0])
    expect(host.querySelector('.rq-title')?.textContent).toBe('Which r1?')
    expect(picked()).toEqual([expect.stringContaining('Beta')])
    expect(written()).toBe('Because')
    await click(host.querySelector<HTMLElement>('.rq-d-actions .btn.primary')!)
    expect(api.answer).toHaveBeenCalledTimes(2)
    expect(vi.mocked(api.answer).mock.calls[1]).toEqual(vi.mocked(api.answer).mock.calls[0])
  })

  it('on the message, from the issue and after leaving it, brings it back there', async () => {
    takenBack()
    await mount(<ReqCard id="r1" me="u1" />)
    await answer()
    await unmount()
    await act(async () => pressToast(lastToast()!))
    await mount(<ReqCard id="r1" me="u1" />)
    expect(picked()).toEqual([expect.stringContaining('Beta')])
    expect(written()).toBe('Because')
  })

  it('of several at once brings each back with its own, ready to send', async () => {
    takenBack()
    const more = applyEvents(useReplica.getState().base, [asked(5, 'r3', 'ACM-1')])
    useReplica.setState({ base: more, view: more })
    await inbox()
    await answer('Alpha', 'First')
    await oneFormOpen()
    await answer('Beta', 'Second')
    expect(['r1', 'r3'].map((id) => request(id).state)).toEqual(['answered', 'answered'])
    await click(button('Undo')[0])
    expect(['r1', 'r3'].map((id) => request(id).state)).toEqual(['pending', 'pending'])
    await oneFormOpen()
    await send()
    await oneFormOpen()
    await send()
    const bodies = vi.mocked(api.answer).mock.calls.map(([id, body]) => [id, body.values])
    const first = ['r1', expect.objectContaining({ plan: { type: 'choice', option: '1', label: 'Alpha' }, why: { type: 'free_text', text: 'First' } })]
    const second = ['r3', expect.objectContaining({ plan: { type: 'choice', option: '2', label: 'Beta' }, why: { type: 'free_text', text: 'Second' } })]
    expect(bodies.slice(0, 2)).toEqual([first, second])
    expect(bodies.slice(2)).toHaveLength(2)
    expect(bodies.slice(2)).toEqual(expect.arrayContaining([first, second]))
  })

  it('of an answer on a card that stayed on screen leaves no control showing it as sent', async () => {
    takenBack()
    await mount(<ReqCard id="r1" me="u1" />)
    await answer()
    await act(async () => pressToast(lastToast()!))
    expect(host.querySelector('.sent')).toBeNull()
    expect(picked()).toEqual([expect.stringContaining('Beta')])
    expect(written()).toBe('Because')
  })

  it('on a message held on screen until the log has the answer still brings it back', async () => {
    vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [closed(6, 'request.reopened', 'r1')] } as never)
    await mount(<ReqCard id="r1" me="u1" />)
    await answer()
    await act(async () => receiveEvents([answeredInLog(5, 'r1')]))
    // Coming back to the issue shows the answered card.
    await unmount()
    await mount(<ReqCard id="r1" me="u1" />)
    await act(async () => pressToast(lastToast()!))
    expect(request('r1').state).toBe('pending')
    expect(picked()).toEqual([expect.stringContaining('Beta')])
    expect(written()).toBe('Because')
  })

  it('on a message left from before the request was reopened elsewhere keeps what was typed since', async () => {
    vi.spyOn(api, 'reopenRequest').mockRejectedValue(new Error('the request is already pending'))
    await mount(<ReqCard id="r1" me="u1" />)
    await answer()
    await act(async () => receiveEvents([answeredInLog(5, 'r1')]))
    await act(async () => receiveEvents([closed(6, 'request.reopened', 'r1')]))
    await write('Newer')
    await act(async () => pressToast(lastToast()!))
    await act(soon)
    expect(written()).toBe('Newer')
    await unmount()
    await mount(<ReqCard id="r1" me="u1" />)
    expect(written()).toBe('Newer')
  })

  it('stays when the log brings the answer and then the reopening', async () => {
    let land: (v: never) => void = () => {}
    vi.spyOn(api, 'reopenRequest').mockReturnValue(new Promise((resolve) => (land = resolve)))
    await inbox()
    await answer()
    await act(async () => void reopenRequest('r1'))
    await act(async () => receiveEvents([answeredInLog(5, 'r1')]))
    expect(kept('r1').values.why).toEqual({ type: 'free_text', text: 'Because' })
    await act(async () => land({ events: [closed(6, 'request.reopened', 'r1')] } as never))
    expect(request('r1').state).toBe('pending')
    expect(kept('r1').values.why).toEqual({ type: 'free_text', text: 'Because' })
  })
})

describe('an answer that is not undone', () => {
  it.each([
    ['the log has it', answeredInLog(5, 'r1')],
    ['its request is withdrawn', closed(5, 'request.resolved', 'r1', { outcome: 'withdrawn' })],
  ])('leaves no draft once %s, also on a page that showed it meanwhile', async (_, over) => {
    await inbox()
    await answer()
    await unmount()
    await inbox()
    await act(async () => receiveEvents([over]))
    expect(kept('r1')).toEqual(initialDraft(request('r1')))
    await act(async () => receiveEvents([closed(6, 'request.reopened', 'r1')]))
    expect(request('r1').state).toBe('pending')
    expect(written()).toBe('')
    expect(picked()).toEqual([])
  })

  it('leaves none when its Undo comes too late', async () => {
    vi.spyOn(api, 'reopenRequest').mockRejectedValue(new Error('an answer can be taken back for ten minutes'))
    await mount(<ReqCard id="r1" me="u1" />)
    await answer()
    await act(async () => receiveEvents([answeredInLog(5, 'r1')]))
    await act(async () => pressToast(lastToast()!))
    await act(soon)
    expect(request('r1').state).toBe('answered')
    expect(kept('r1')).toEqual(initialDraft(request('r1')))
  })
})
