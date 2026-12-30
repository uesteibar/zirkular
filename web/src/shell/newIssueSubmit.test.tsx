// @vitest-environment jsdom
import type { Editor } from '@tiptap/core'
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest'
import { api } from '../api'
import { useUploads } from '../replica/fileActions'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member, type Status } from '../replica/types'
import { dismissWaitingAsk, WAITING_QUESTION } from '../replica/waiting'
import { useSession } from '../session'
import { MenuHost, useMenu } from '../ui/menu'
import { pickFiles } from '../ui/pickFiles'
import { useUi } from '../ui/state'
import { WaitingHost } from '../views/issue/WaitingPrompt'
import { forgetUnsent, newIssueDraft } from '../views/unsent'
import { NewIssue } from './NewIssue'
import { setCurrentWorkspace } from './workspace'

vi.mock('../ui/pickFiles', () => ({ pickFiles: vi.fn(async () => []) }))
// TipTap binds Mod-Enter once per process, from the platform it sees first: this file is the Mac one, where ⌘ is Mod.
vi.hoisted(() => Object.defineProperty(navigator, 'platform', { value: 'MacIntel', configurable: true }))

const TEXT = 'Keep this text'
const NEVER = () => new Promise<never>(() => {})
const preview = { sentence: 'Every Monday', tz: 'UTC', next: [Date.UTC(2027, 2, 8, 12)] } as never

const SUBMIT_KEYS: [string, KeyboardEventInit][] = [
  ['⌘↵', { metaKey: true }],
  ['Ctrl+↵', { ctrlKey: true }],
]

const project: LogEvent = { seq: 1, at: 1, actor: 'u1', kind: 'project.created', issue_key: null, payload: { id: 'p1', key: 'ACME', name: 'Acme' } }
const ane: LogEvent = { seq: 2, at: 2, actor: 'u1', kind: 'member.joined', issue_key: null, payload: { id: 'u1', name: 'Ane', short: 'Ane', kind: 'human' } }
const made = { issue: { key: 'ACME-1' }, events: [] } as unknown as Awaited<ReturnType<typeof api.createIssue>>

let root: Root
let host: HTMLElement
let create: MockInstance<typeof api.createIssue>
let createRecurring: MockInstance<typeof api.createRecurrence>

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  const base = applyEvents(EMPTY_REPLICA, [project, ane])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUploads.setState({ items: [], held: {}, pending: {} })
  useUi.setState({ newIssue: null, dailyDay: null })
  useMenu.setState({ menu: null, lastClosed: null })
  forgetUnsent()
  setCurrentWorkspace('home')
  // jsdom has no layout: the @ menu scrolls its active row into view, which only a browser can do.
  Element.prototype.scrollIntoView = () => {}
  create = vi.spyOn(api, 'createIssue').mockResolvedValue(made)
  createRecurring = vi.spyOn(api, 'createRecurrence').mockImplementation(NEVER)
  vi.spyOn(api, 'previewRecurrence').mockResolvedValue(preview)
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  useUi.setState({ newIssue: null } as never)
  useMenu.setState({ menu: null, lastClosed: null })
  dismissWaitingAsk()
  forgetUnsent()
  setCurrentWorkspace('')
  vi.restoreAllMocks()
})

const open = async (status: Status = 'todo') => {
  useUi.getState().openNewIssue(status)
  await act(async () =>
    root.render(
      <MemoryRouter>
        <NewIssue />
        <WaitingHost />
        <MenuHost />
      </MemoryRouter>,
    ),
  )
}
/** A recurring issue: the dialog opens with the repeat a draft kept. */
const openRecurring = async () => {
  newIssueDraft().write({ title: 'Weekly review', description: '', project: 'p1', epic: null, status: 'todo', assignee: null, complexity: null, labels: [], extraLabels: [], due: null, repeat: { text: 'every monday', tz: null, preview }, files: [] })
  await open()
}

const type = (input: HTMLInputElement | HTMLTextAreaElement, value: string) =>
  act(() => {
    Object.getOwnPropertyDescriptor(Object.getPrototypeOf(input), 'value')!.set!.call(input, value)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
const title = () => host.querySelector<HTMLTextAreaElement>('#ni-title')!
const description = () => host.querySelector<HTMLElement & { editor: Editor }>('.ProseMirror')!
const editor = () => description().editor
const write = (text: string) => act(async () => void editor().commands.insertContent(text))
const ENTER_KEY_CODE = 13
/** A browser's Enter also carries its key code, which ProseMirror reads: it prevents the default of every Enter it sees. */
const press = (key: string, held: KeyboardEventInit = {}, on: Element = description()) =>
  act(async () => {
    const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...held })
    if (key === 'Enter') Object.defineProperty(event, 'keyCode', { value: ENTER_KEY_CODE })
    on.dispatchEvent(event)
  })
const dialog = (name: string) => host.querySelector(`[role="dialog"][aria-label="${name}"]`)
const note = () => host.querySelector<HTMLInputElement>(`input[aria-label="${WAITING_QUESTION}"]`)
const click = (el: HTMLElement) => act(async () => el.click())
const attachButton = () => host.querySelector<HTMLButtonElement>('button[aria-label="Attach file"]')!

describe('⌘↵ in the description of New issue', () => {
  it.each(SUBMIT_KEYS)('creates the issue once with the text, and adds no line break, on %s', async (_, held) => {
    await open()
    type(title(), 'Launch banner')
    await write(TEXT)
    await press('Enter', held)
    expect(create).toHaveBeenCalledTimes(1)
    expect(create.mock.calls[0]![0]).toEqual(expect.objectContaining({ title: 'Launch banner', description: TEXT }))
    expect(useUi.getState().newIssue).toBeNull()
  })

  it.each(SUBMIT_KEYS)('creates the issue once with the text when the key is pressed in the title, on %s', async (_, held) => {
    await open()
    type(title(), 'Launch banner')
    await write(TEXT)
    await press('Enter', held, title())
    expect(create).toHaveBeenCalledTimes(1)
    expect(create.mock.calls[0]![0]).toEqual(expect.objectContaining({ title: 'Launch banner', description: TEXT }))
  })

  it('leaves the issue alone for a ⌘ shortcut that is not ⌘↵', async () => {
    await open()
    type(title(), 'Launch banner')
    await write(TEXT)
    await press('s', { metaKey: true })
    expect(create).not.toHaveBeenCalled()
  })

  it.each(SUBMIT_KEYS)('makes the recurring issue once with the text, on %s, when the dialog repeats', async (_, held) => {
    await openRecurring()
    await write(TEXT)
    await press('Enter', held)
    expect(create).not.toHaveBeenCalled()
    expect(createRecurring).toHaveBeenCalledTimes(1)
    expect(createRecurring.mock.calls[0]![1]).toEqual(expect.objectContaining({ title: 'Weekly review', description: TEXT }))
  })

  it('does nothing with no title, and adds no line break', async () => {
    await open()
    await write(TEXT)
    const before = editor().getJSON()
    await press('Enter', { metaKey: true })
    expect(create).not.toHaveBeenCalled()
    expect(editor().getJSON()).toEqual(before)
  })

  it('does nothing while a file is uploading, and adds no line break', async () => {
    vi.spyOn(api, 'uploadPendingFile').mockImplementation(NEVER)
    vi.mocked(pickFiles).mockResolvedValueOnce([new File(['plan'], 'plan.pdf')])
    await open()
    type(title(), 'Launch banner')
    await write(TEXT)
    await click(attachButton())
    expect(host.textContent).toContain('Uploading')
    const before = editor().getJSON()
    await press('Enter', { metaKey: true })
    expect(create).not.toHaveBeenCalled()
    expect(editor().getJSON()).toEqual(before)
  })

  it('opens the Waiting note, and its Enter creates the issue once', async () => {
    await open('waiting')
    type(title(), 'Launch banner')
    await write(TEXT)
    await press('Enter', { metaKey: true })
    expect(create).not.toHaveBeenCalled()
    expect(dialog('New issue in Waiting')).not.toBeNull()

    type(note()!, 'legal')
    await press('Enter', {}, note()!)
    expect(create).toHaveBeenCalledTimes(1)
    expect(create.mock.calls[0]![0]).toEqual(expect.objectContaining({ title: 'Launch banner', description: TEXT, note: 'legal' }))
  })

  it('picks the highlighted mention and creates nothing while the @ menu is open', async () => {
    await open()
    type(title(), 'Launch banner')
    await write('Ask @')
    expect(useMenu.getState().menu).not.toBeNull()
    await press('Enter', { metaKey: true })
    expect(create).not.toHaveBeenCalled()
    expect(useMenu.getState().menu).toBeNull()
    expect(JSON.stringify(editor().getJSON())).toContain('"type":"mention"')
    expect(JSON.stringify(editor().getJSON())).not.toContain('hardBreak')
  })

  it('keeps Enter and Shift+Enter as line breaks, and creates nothing', async () => {
    await open()
    type(title(), 'Launch banner')
    await write('one')
    await press('Enter')
    await write('two')
    await press('Enter', { shiftKey: true })
    await write('three')
    expect(create).not.toHaveBeenCalled()
    expect(editor().getJSON().content).toEqual([
      { type: 'paragraph', content: [{ type: 'text', text: 'one' }] },
      { type: 'paragraph', content: [{ type: 'text', text: 'two' }, { type: 'hardBreak' }, { type: 'text', text: 'three' }] },
    ])
  })
})
