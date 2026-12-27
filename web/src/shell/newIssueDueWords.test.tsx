// @vitest-environment jsdom
import { act, StrictMode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest'
import { api, type Member } from '../api'
import { useUploads } from '../replica/fileActions'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Status } from '../replica/types'
import { dismissWaitingAsk } from '../replica/waiting'
import { useSession } from '../session'
import { closeDuePicker, useDuePicker } from '../ui/DueDatePicker'
import type { Due } from '../ui/dueDate'
import { useUi } from '../ui/state'
import { resetToasts, useToast } from '../ui/toast'
import { WaitingHost } from '../views/issue/WaitingPrompt'
import { forgetUnsent, newIssueDraft, type NewIssueDraft } from '../views/unsent'
import { NewIssue } from './NewIssue'
import { setCurrentWorkspace } from './workspace'

const SUNDAY = new Date('2026-12-27T14:00')
const event = (seq: number, kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key, payload })

let root: Root | null = null
let host: HTMLElement
let create: MockInstance<typeof api.createIssue>

const open = async ({ status, day = null }: { status?: Status; day?: string | null } = {}) => {
  useUi.setState({ dailyDay: day })
  useUi.getState().openNewIssue(status)
  await act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <StrictMode>
        <MemoryRouter initialEntries={['/acme/project/p1']}>
          <NewIssue />
          <WaitingHost />
        </MemoryRouter>
      </StrictMode>,
    )
  })
}
const close = async () => {
  await act(async () => useUi.getState().closeNewIssue())
  await act(async () => root?.unmount())
  root = null
  host?.remove()
}

const title = () => host.querySelector<HTMLTextAreaElement>('#ni-title')!
const typeTitle = (text: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(title(), text)
    title().dispatchEvent(new Event('input', { bubbles: true }))
  })
const editor = () => host.querySelector<HTMLElement & { editor: import('@tiptap/core').Editor }>('.ProseMirror')!.editor
const describeIt = (text: string) => act(async () => void editor().commands.insertContent(text))
const button = (name: string) => [...host.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent ?? '').trim().startsWith(name))
const click = (name: string) => act(async () => void button(name)!.click())
/** Resolves to whether the key was taken. */
const press = async (key: string, on: Element) => {
  const e = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true })
  await act(async () => void on.dispatchEvent(e))
  return e.defaultPrevented
}
const chip = () => host.querySelector('[data-menu="ni-due"]')
/** The chip, "blue" when its date comes from words, and the offer beside or in place of it. */
const due = () => [chip() && `${chip()!.textContent!.trim()}${chip()!.classList.contains('from-words') ? ' (blue)' : ''}`, host.querySelector('.due-offer')?.textContent?.replace('Tab', '').trim()].filter(Boolean)
const inTitle = () => host.querySelector('.ni-title-back mark')?.textContent
const inDescription = () => host.querySelector('.ProseMirror .due-words')?.textContent
const pickByHand = async (to: Due | null) => {
  await act(async () => (chip() as HTMLElement).click())
  await act(async () => useDuePicker.getState().open!.draft!.onChoose(to))
  await act(async () => closeDuePicker())
  useDuePicker.setState({ lastClosed: null })
}
const sent = () => create.mock.lastCall![0]
const caretAtEnd = () => title().setSelectionRange(title().value.length, title().value.length)
const draft = (over: Partial<NewIssueDraft>): NewIssueDraft => ({ title: '', description: '', project: 'p1', epic: null, status: 'todo', assignee: null, complexity: null, labels: [], extraLabels: [], due: null, repeat: null, files: [], ...over })
const repeat = { text: 'every monday', tz: null, preview: { sentence: 'Every Monday', tz: 'UTC', next: [Date.UTC(2027, 0, 4, 12)] } as never }

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  vi.useFakeTimers({ toFake: ['Date'], now: SUNDAY })
  const base = applyEvents(EMPTY_REPLICA, [event(1, 'project.created', { id: 'p1', key: 'ACM', name: 'Acme' })])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUploads.setState({ items: [], held: {}, pending: {} })
  useUi.setState({ newIssue: null, dailyDay: null })
  resetToasts()
  forgetUnsent()
  setCurrentWorkspace('acme')
  create = vi.spyOn(api, 'createIssue').mockResolvedValue({ events: [], issue: { key: 'ACM-7' } } as never)
})
afterEach(async () => {
  if (root) await close()
  dismissWaitingAsk()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('a date in the title of a new issue', () => {
  it('fills the due date, and its words leave the title that is sent', async () => {
    await open()
    await typeTitle('Send the invoice friday at 3pm')
    expect(due()).toEqual(['Due Fri 1 Jan 2027, 15:00 (blue)'])
    expect(inTitle()).toBe('friday at 3pm')
    await click('Create issue')
    expect(sent()).toMatchObject({ title: 'Send the invoice', due_date: '2027-01-01', due_time: '15:00' })
  })

  it('is undone with Backspace right after its words, and the next one deletes', async () => {
    await open()
    await typeTitle('Send the invoice friday')
    caretAtEnd()
    expect(await press('Backspace', title())).toBe(true)
    expect(due()).toEqual(['Due date'])
    expect(inTitle()).toBeUndefined()
    expect(await press('Backspace', title())).toBe(false)
    await click('Create issue')
    expect(sent().title).toBe('Send the invoice friday')
    expect(sent()).not.toHaveProperty('due_date')
  })

  it('is undone with a click on its words, and a click beside them only moves the caret', async () => {
    await open()
    await typeTitle('Send the invoice friday')
    const box = new DOMRect(100, 10, 50, 20)
    vi.spyOn(host.querySelector('.ni-title-back mark')!, 'getClientRects').mockReturnValue([box] as unknown as DOMRectList)
    const clickAt = (clientX: number) => act(async () => void title().dispatchEvent(new MouseEvent('click', { bubbles: true, clientX, clientY: 20 })))
    await clickAt(200)
    expect(due()).toEqual(['Due Fri 1 Jan 2027 (blue)'])
    await clickAt(120)
    expect(due()).toEqual(['Due date'])
  })

  it('takes the place of the day Daily opened it with, which comes back when it is undone', async () => {
    await open({ day: '2026-12-30' })
    expect(due()).toEqual(['Due Wed 30 Dec'])
    await typeTitle('Send the invoice friday')
    expect(due()).toEqual(['Due Fri 1 Jan 2027 (blue)'])
    caretAtEnd()
    await press('Backspace', title())
    expect(due()).toEqual(['Due Wed 30 Dec'])
  })

  it('gives way to a date picked by hand, also to none, and its words stay in the title', async () => {
    await open()
    await typeTitle('Send the invoice friday')
    await pickByHand({ day: '2027-03-09', time: null })
    expect(due()).toEqual(['Due Tue 9 Mar 2027'])
    expect(inTitle()).toBeUndefined()
    await pickByHand(null)
    expect(due()).toEqual(['Due date'])
    await click('Create issue')
    expect(sent().title).toBe('Send the invoice friday')
  })

  it('takes no line break', async () => {
    await open()
    await typeTitle('Send the\ninvoice')
    expect(title().value).toBe('Send the invoice')
    expect(await press('Enter', title())).toBe(true)
  })

  it('follows the clock past midnight', async () => {
    vi.useFakeTimers({ now: new Date('2026-12-27T23:59:30') })
    await open()
    await typeTitle('Send the invoice tomorrow')
    expect(due()).toEqual(['Due Tomorrow (blue)'])
    await act(async () => vi.advanceTimersByTime(31_000))
    await click('Create issue')
    expect(sent()).toMatchObject({ title: 'Send the invoice', due_date: '2026-12-29' })
  })
})

describe('a date in the description of a new issue', () => {
  const text = 'The registrar needs it by Jan 15.'

  it('is only offered, and sets nothing until it is accepted', async () => {
    await open()
    await typeTitle('Renew the domain')
    await describeIt(text)
    expect(due()).toEqual(['Due Fri 15 Jan 2027?'])
    expect(inDescription()).toBe('by Jan 15')
    await click('Create issue')
    expect(sent()).not.toHaveProperty('due_date')
  })

  it('is set once accepted, and the description is sent as it was typed', async () => {
    await open()
    await typeTitle('Renew the domain')
    await describeIt(text)
    await click('Due Fri 15 Jan 2027?')
    expect(due()).toEqual(['Due Fri 15 Jan 2027 (blue)'])
    await click('Create issue')
    expect(sent()).toMatchObject({ title: 'Renew the domain', description: text, due_date: '2027-01-15' })
  })

  it('is turned down with the × and not offered again', async () => {
    await open()
    await describeIt(text)
    await click('Not a due date')
    expect(due()).toEqual(['Due date'])
    expect(inDescription()).toBeUndefined()
    await describeIt(' Ask Ane.')
    expect(due()).toEqual(['Due date'])
  })

  it('leaves the date that would be sent in view while it is offered', async () => {
    await open({ day: '2026-12-30' })
    await describeIt(text)
    expect(due()).toEqual(['Due Wed 30 Dec', 'Due Fri 15 Jan 2027?'])
  })

  it('is said in the status line when it is offered, and when it is set', async () => {
    const said = () => [...host.querySelectorAll('[role="status"]')].map((s) => s.textContent).join('')
    await open()
    await describeIt(text)
    expect(said()).toBe('Due date suggested: Friday, 15 January 2027')
    await click('Due Fri 15 Jan 2027?')
    expect(said()).toBe('Due date set: Friday, 15 January 2027, from “by Jan 15”')
  })
})

describe('a new issue that repeats', () => {
  it('reads no date from its words', async () => {
    const recurring = vi.spyOn(api, 'createRecurrence').mockResolvedValue({ events: [], recurrence: { id: 'r1' } } as never)
    vi.spyOn(api, 'previewRecurrence').mockResolvedValue(repeat.preview)
    newIssueDraft().write(draft({ title: 'Send the invoice friday', repeat }))
    await open()
    expect(inTitle()).toBeUndefined()
    await click('Create recurring issue')
    expect(recurring.mock.lastCall![1]).toMatchObject({ title: 'Send the invoice friday' })
  })
})

describe('a kept draft with dates in words', () => {
  const later = (at: string) => vi.setSystemTime(new Date(at))

  it('opens with what was undone, and reads the rest on the day it opens', async () => {
    await open()
    await typeTitle('Send the invoice friday')
    caretAtEnd()
    await press('Backspace', title())
    await describeIt('Ane needs it by tomorrow')
    await click('Due Tomorrow?')
    await close()
    later('2026-12-29T09:00')
    await open()
    expect(inTitle()).toBeUndefined()
    expect(due()).toEqual(['Due Tomorrow (blue)'])
    await click('Create issue')
    expect(sent()).toMatchObject({ title: 'Send the invoice friday', due_date: '2026-12-30' })
  })

  it('opens with the date picked by hand', async () => {
    await open()
    await typeTitle('Send the invoice friday')
    await pickByHand(null)
    await close()
    await open()
    expect(due()).toEqual(['Due date'])
  })

  it('counts the date of an older version as picked by hand', async () => {
    newIssueDraft().write(draft({ title: 'Send the invoice friday', due: { day: '2027-03-09', time: null } }))
    await open()
    expect(due()).toEqual(['Due Tue 9 Mar 2027'])
    await click('Create issue')
    expect(sent()).toMatchObject({ title: 'Send the invoice friday', due_date: '2027-03-09' })
  })

  it('takes the day Daily shows over an accepted one, but not over the title', async () => {
    await open()
    await describeIt('Ane needs it by Jan 15')
    await click('Due Fri 15 Jan 2027?')
    await close()
    await open({ day: '2026-12-30' })
    expect(due()).toEqual(['Due Wed 30 Dec', 'Due Fri 15 Jan 2027?'])
    await typeTitle('Send it friday')
    expect(due()).toEqual(['Due Fri 1 Jan 2027 (blue)'])
  })

  it('is not written by opening it on another day', async () => {
    await open()
    await typeTitle('Send the invoice tomorrow')
    await close()
    const before = JSON.stringify(newIssueDraft().read())
    later('2026-12-30T09:00')
    await open()
    expect(due()).toEqual(['Due Tomorrow (blue)'])
    await close()
    expect(JSON.stringify(newIssueDraft().read())).toBe(before)
  })

  it('comes back from a discard with its state, and keeps what was turned down since', async () => {
    await open()
    await describeIt('Ane needs it by Jan 15')
    await click('Due Fri 15 Jan 2027?')
    await close()
    await open()
    await click('Discard draft')
    expect(due()).toEqual(['Due date'])
    await typeTitle('Call Ane friday')
    caretAtEnd()
    await press('Backspace', title())
    await act(async () => useToast.getState().toasts.at(-1)!.undo!())
    expect(title().value).toBe('Call Ane friday')
    expect(due()).toEqual(['Due Fri 15 Jan 2027 (blue)'])
    expect(inTitle()).toBeUndefined()
  })
})

describe('the title a create goes out with', () => {
  it('is left as typed in a dialog whose create failed', async () => {
    create.mockRejectedValue(new TypeError('Failed to fetch'))
    await open()
    await typeTitle('Send the invoice friday')
    await click('Create issue')
    expect(sent().title).toBe('Send the invoice')
    expect(title().value).toBe('Send the invoice friday')
    expect(due()).toEqual(['Due Fri 1 Jan 2027 (blue)'])
  })

  it('is the one the Waiting prompt shows', async () => {
    await open({ status: 'waiting' })
    await typeTitle('Send the invoice friday')
    await click('Create issue')
    const prompt = host.querySelector('[role="dialog"][aria-label="New issue in Waiting"]')!
    expect(prompt.textContent).toContain('Send the invoice')
    expect(prompt.textContent).not.toContain('friday')
  })

  it('is the one looked for when the page was reloaded before the answer', async () => {
    create.mockImplementation(() => new Promise(() => {}))
    await open()
    await typeTitle('Send the invoice friday')
    await click('Create issue')
    await close()
    const issue = { project_id: 'p1', number: 4, epic_id: null, title: 'Send the invoice', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' }
    await act(async () => receiveEvents([event(4, 'issue.created', issue, 'ACM-4')]))
    await open()
    expect(title().value).toBe('')
  })
})
