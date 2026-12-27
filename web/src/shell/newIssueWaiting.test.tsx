// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest'
import { api, ApiError } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member, type Status } from '../replica/types'
import { dismissWaitingAsk, useWaitingAsk, WAITING_QUESTION } from '../replica/waiting'
import { useSession } from '../session'
import { useUi } from '../ui/state'
import { WaitingHost } from '../views/issue/WaitingPrompt'
import { NewIssue } from './NewIssue'
import { setCurrentWorkspace } from './workspace'

let root: Root
let host: HTMLElement
let create: MockInstance<typeof api.createIssue>

const project: LogEvent = { seq: 1, at: 1, actor: 'u1', kind: 'project.created', issue_key: null, payload: { id: 'p1', key: 'ACME', name: 'Acme' } }
const made = { issue: { key: 'ACME-1' }, events: [] } as unknown as Awaited<ReturnType<typeof api.createIssue>>

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  const base = applyEvents(EMPTY_REPLICA, [project])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  setCurrentWorkspace('home')
  create = vi.spyOn(api, 'createIssue').mockResolvedValue(made)
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  useUi.setState({ newIssue: null, toast: null } as never)
  dismissWaitingAsk()
  setCurrentWorkspace('')
  vi.restoreAllMocks()
})

const open = async (status: Status) => {
  useUi.getState().openNewIssue(status)
  await act(async () =>
    root.render(
      <MemoryRouter>
        <NewIssue />
        <WaitingHost />
      </MemoryRouter>,
    ),
  )
}

const type = (input: HTMLInputElement | HTMLTextAreaElement, value: string) =>
  act(() => {
    Object.getOwnPropertyDescriptor(Object.getPrototypeOf(input), 'value')!.set!.call(input, value)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })

const title = () => host.querySelector<HTMLTextAreaElement>('#ni-title')!
const note = () => host.querySelector<HTMLInputElement>(`input[aria-label="${WAITING_QUESTION}"]`)
const press = (key: string, more: KeyboardEventInit = {}, on: Element = document.activeElement ?? document.body) =>
  act(async () => void on.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...more })))
const createButton = (scope: Element) => [...scope.querySelectorAll('button')].find((b) => b.textContent?.startsWith('Create issue'))!
const dialog = (name: string) => host.querySelector(`[role="dialog"][aria-label="${name}"]`)
const click = (el: HTMLElement) => act(async () => el.click())

describe('New issue with the status Waiting', () => {
  it('asks what it waits for when Create is pressed, and creates with the note', async () => {
    await open('waiting')
    type(title(), 'Launch banner')
    await click(createButton(dialog('New issue')!))

    const prompt = dialog('New issue in Waiting')!
    expect(prompt.textContent).toContain('Launch banner')
    expect(create).not.toHaveBeenCalled()
    expect(createButton(prompt).disabled).toBe(true)

    type(note()!, '  the wording, from legal ')
    await click(createButton(prompt))
    expect(create.mock.calls.map(([body]) => body)).toEqual([expect.objectContaining({ title: 'Launch banner', status: 'waiting', note: 'the wording, from legal' })])
    expect(useUi.getState().newIssue).toBeNull()
  })

  it('goes back to New issue with what was typed when the prompt is closed, one Escape at a time', async () => {
    await open('waiting')
    type(title(), 'Launch banner')
    await press('Enter', { metaKey: true }, title())
    expect(note()).not.toBeNull()

    await press('Escape', {}, note()!)
    expect(note()).toBeNull()
    expect(title().value).toBe('Launch banner')
    expect(useUi.getState().newIssue).not.toBeNull()
    expect(create).not.toHaveBeenCalled()
  })

  it('sends one create for Cmd+Enter in the prompt', async () => {
    await open('waiting')
    type(title(), 'Launch banner')
    await click(createButton(dialog('New issue')!))
    type(note()!, 'legal')
    await press('Enter', { metaKey: true }, note()!)
    expect(create).toHaveBeenCalledTimes(1)
    expect(useWaitingAsk.getState().ask).toBeNull()
  })

  it('keeps the note for the next try when the create fails', async () => {
    create.mockRejectedValueOnce(new ApiError(409, 'conflict', 'Try again'))
    await open('waiting')
    type(title(), 'Launch banner')
    await click(createButton(dialog('New issue')!))
    type(note()!, 'legal')
    await click(createButton(dialog('New issue in Waiting')!))
    expect(title().value).toBe('Launch banner')

    await click(createButton(dialog('New issue')!))
    expect(note()!.value).toBe('legal')
  })

  it('writes nothing when the prompt is answered after the workspace was left', async () => {
    await open('waiting')
    type(title(), 'Launch banner')
    await click(createButton(dialog('New issue')!))
    const { send } = useWaitingAsk.getState().ask!
    setCurrentWorkspace('')
    setCurrentWorkspace('work')
    await act(async () => void send('legal'))
    expect(create).not.toHaveBeenCalled()
  })

  it('asks nothing in another status', async () => {
    await open('todo')
    type(title(), 'Footer link')
    await click(createButton(dialog('New issue')!))
    expect(note()).toBeNull()
    expect(create.mock.calls[0]![0]).not.toHaveProperty('note')
  })
})
