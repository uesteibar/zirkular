// @vitest-environment jsdom
import type { Editor } from '@tiptap/react'
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type IssuePatch, type Member } from '../api'
import { SAVE_DELAY_MS } from '../editor/autosave'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import DescriptionEdit from './DescriptionEdit'
import { TitleEdit } from './IssueEdit'

const ME = 'u1'
const OTHER = 'u2'

let seq: number
let issues = 0
let key: string
/** What `api.updateIssue` was asked to write, in order. */
let written: IssuePatch[]
/** While true the server answers 503. */
let down: boolean
let root: Root
let host: HTMLElement

const event = (actor: string, kind: string, payload: object): LogEvent => ({ seq: ++seq, at: seq * 1_000, actor, kind, issue_key: key, payload })

type Field = 'title' | 'description'
const stored = (field: Field) => useReplica.getState().view.issues[key]![field]

function change(actor: string, patch: IssuePatch) {
  const payload = Object.fromEntries(Object.entries(patch).map(([f, to]) => [f, { from: stored(f as Field), to }]))
  return event(actor, 'issue.updated', payload)
}

/** Someone else writes the field, and the log tells us. */
const theyWrite = (patch: IssuePatch) => act(async () => receiveEvents([change(OTHER, patch)]))

function open() {
  const issue = useReplica.getState().view.issues[key]!
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() => root.render(<Page issueKey={issue.key} />))
}

function Page({ issueKey }: { issueKey: string }) {
  const issue = useReplica((s) => s.view.issues[issueKey]!)
  return (
    <MemoryRouter>
      <TitleEdit issue={issue} />
      <DescriptionEdit issue={issue} />
    </MemoryRouter>
  )
}

async function leave() {
  await act(async () => root.unmount())
  host.remove()
}

const wait = (ms = SAVE_DELAY_MS * 2) => act(async () => void (await vi.advanceTimersByTimeAsync(ms)))

const titleBox = () => host.querySelector<HTMLTextAreaElement>('textarea[aria-label="Title"]')!
const editorBox = () => host.querySelector<HTMLElement & { editor: Editor }>('.ProseMirror')!
const boxOf = (field: Field) => (field === 'title' ? titleBox() : editorBox())
const shown = (field: Field) => (field === 'title' ? titleBox().value : editorBox().textContent)

const focus = (field: Field) => act(async () => void boxOf(field).focus())
const blur = (field: Field) => act(async () => void boxOf(field).blur())

/** Replaces the whole text of the focused field, as typing does. */
async function type(field: Field, text: string) {
  await act(async () => {
    if (field === 'title') {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(titleBox(), text)
      titleBox().dispatchEvent(new Event('input', { bubbles: true }))
    } else {
      editorBox().editor.commands.setContent(text, { emitUpdate: true })
    }
  })
}

const clash = () => host.querySelector('.ed-clash')
const press = (label: string) =>
  act(async () => void [...host.querySelectorAll('button')].find((b) => b.textContent === label)!.click())

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  vi.useFakeTimers()
  seq = 0
  written = []
  down = false
  key = `ZIR-${++issues}`
  useSession.setState({ member: { id: ME, name: 'Ane' } as Member })
  const created = event(ME, 'issue.created', {
    project_id: 'p1', number: issues, epic_id: null, title: 'Old title', description: 'old line',
    status: 'todo', assignee_id: null, labels: [], rank: 'V',
  })
  const base = applyEvents(EMPTY_REPLICA, [created])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  vi.spyOn(api, 'updateIssue').mockImplementation(async (_, patch) => {
    if (down) throw new ApiError(503, 'unavailable', 'Try later')
    written.push(patch)
    const events = [change(ME, patch)]
    receiveEvents(events)
    return { events }
  })
})
afterEach(async () => {
  await leave()
  resetToasts()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe.each<{ field: Field; first: string }>([
  { field: 'title', first: 'Old title' },
  { field: 'description', first: 'old line' },
])('the $field, with two people', ({ field, first }) => {
  it('follows the server while the caret is there and nothing was typed, and keeps it on leaving', async () => {
    open()
    await focus(field)
    await theyWrite({ [field]: 'Their text' })
    expect(shown(field)).toBe('Their text')
    await blur(field)
    await wait()
    expect(shown(field)).toBe('Their text')
    expect(clash()).toBeNull()
    expect(written).toEqual([])
  })

  it('saves a text typed again after someone else changed it', async () => {
    open()
    await focus(field)
    await type(field, 'Mine')
    await blur(field)
    await wait()
    await theyWrite({ [field]: 'Their text' })
    await focus(field)
    await type(field, 'Mine')
    await blur(field)
    await wait()
    expect(stored(field)).toBe('Mine')
    expect(written).toEqual([{ [field]: 'Mine' }, { [field]: 'Mine' }])
  })

  it('says someone else changed it while you typed, and keeps your text on screen', async () => {
    open()
    await focus(field)
    await type(field, 'Mine')
    await wait()
    await theyWrite({ [field]: 'Their text' })
    await blur(field)
    await wait()
    expect(shown(field)).toBe('Mine')
    expect(clash()?.textContent).toContain('also edited this')
    await press('View their version')
    expect(clash()?.textContent).toContain('Their text')
  })

  it('shows what the server has when the caret comes back, so a letter goes on top of their text', async () => {
    open()
    await focus(field)
    await type(field, 'Mine')
    await wait()
    await theyWrite({ [field]: 'Their text' })
    await blur(field)
    await focus(field)
    expect(shown(field)).toBe('Their text')
    await type(field, 'Their text!')
    await blur(field)
    await wait()
    expect(stored(field)).toBe('Their text!')
  })

  it('Use theirs drops the text still waiting to be saved', async () => {
    down = true
    open()
    await focus(field)
    await type(field, 'Mine')
    await wait()
    await theyWrite({ [field]: 'Their text' })
    await blur(field)
    await wait()
    await press('View their version')
    down = false
    await press('Use theirs')
    await wait()
    await act(async () => lastToast()?.undo?.())
    await leave()
    await wait()
    expect(stored(field)).toBe('Their text')
    expect(written).toEqual([])
    open()
    expect(shown(field)).toBe('Their text')
  })

  it('keeps the text of a failed save when you leave the issue and come back, and Retry saves it', async () => {
    down = true
    open()
    await focus(field)
    await type(field, 'Mine')
    await wait()
    await blur(field)
    await leave()
    await wait()
    open()
    await wait()
    expect(shown(field)).toBe('Mine')
    expect(stored(field)).toBe(first)
    down = false
    await act(async () => lastToast()!.undo!())
    await wait()
    expect(stored(field)).toBe('Mine')
    expect(written).toEqual([{ [field]: 'Mine' }])
  })

  it('names a change made while a failed save waits', async () => {
    down = true
    open()
    await focus(field)
    await type(field, 'Mine')
    await wait()
    await blur(field)
    await theyWrite({ [field]: 'Their text' })
    expect(shown(field)).toBe('Mine')
    expect(clash()?.textContent).toContain('also edited this')
  })

  it('writes nothing on leaving once the typed text is saved', async () => {
    open()
    await focus(field)
    await type(field, 'Mine')
    await wait()
    await theyWrite({ [field]: 'Their text' })
    await blur(field)
    await leave()
    await wait()
    expect(written).toEqual([{ [field]: 'Mine' }])
    expect(stored(field)).toBe('Their text')
    open()
  })
})

describe('an emptied title', () => {
  it('saves nothing, also over a rename that lands before the save would have gone', async () => {
    open()
    await focus('title')
    await type('title', '')
    await theyWrite({ title: 'Their text' })
    await wait()
    await blur('title')
    await wait()
    expect(written).toEqual([])
    expect(shown('title')).toBe('Their text')
  })
})

// A click focuses the editor halfway through handling it: swapping the text right then left it with positions that
// no longer exist.
it('swaps the description only once whatever focused it is done with it', async () => {
  open()
  await focus('description')
  await type('description', 'Mine, a long enough line')
  await wait()
  await theyWrite({ description: 'Short' })
  await blur('description')
  let during: string | null = null
  await act(async () => {
    boxOf('description').focus()
    during = shown('description')
  })
  expect(during).toBe('Mine, a long enough line')
  expect(shown('description')).toBe('Short')
})
