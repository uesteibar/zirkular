// @vitest-environment jsdom
import { act, StrictMode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useUploads } from '../replica/fileActions'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type IssueFile, type LogEvent, type Status } from '../replica/types'
import { useSession } from '../session'
import { useMenu } from '../ui/menu'
import { pickFiles } from '../ui/pickFiles'
import { useUi } from '../ui/state'
import { dismissToast, resetToasts, showToast, useToast } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { ToastView } from '../ui/toast-view'
import { deleteDraftFiles, forgetUnsent, newIssueDraft } from '../views/unsent'
import { NewIssue } from './NewIssue'
import { WaitingHost } from '../views/issue/WaitingPrompt'
import { dismissWaitingAsk, useWaitingAsk, WAITING_QUESTION } from '../replica/waiting'
import { leave } from './WorkspaceGate'
import { setCurrentWorkspace } from './workspace'

vi.mock('../ui/pickFiles', () => ({ pickFiles: vi.fn(async () => []) }))

const event = (seq: number, kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key, payload })
const events = [
  event(1, 'project.created', { id: 'p1', key: 'ACM', name: 'Acme' }),
  event(2, 'project.created', { id: 'p2', key: 'OTH', name: 'Other' }),
  event(3, 'epic.created', { id: 'e2', project_id: 'p2', name: 'Launch' }),
]
const plan: IssueFile = { id: 'a_1', issue_key: null as never, name: 'plan.pdf', size: 4, type: 'application/pdf', sha256: 'x', by: 'u1', at: 3_000 }

let root: Root | null = null
/** The toast lives beside the dialog, and stays when it closes. */
let toasts: Root
let toastHost: HTMLElement
let host: HTMLElement
/** Open the dialog from the page of a project, as its button does. */
const open = async (project = 'p1', status?: Status) => {
  useUi.getState().openNewIssue(status)
  await mount(project)
}
/** The dialog on the page of a project, as whoever opened it left the store. */
const mount = async (project: string) => {
  await act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <StrictMode>
        <MemoryRouter initialEntries={[`/acme/project/${project}`]}>
          <NewIssue />
          <WaitingHost />
        </MemoryRouter>
      </StrictMode>,
    )
  })
}
const unmount = () =>
  act(async () => {
    root?.unmount()
    root = null
    host?.remove()
  })
/** Cancel, the scrim and Escape all end here: the dialog closes and is gone. */
const close = async () => {
  await act(async () => useUi.getState().closeNewIssue())
  await unmount()
}

const titleIn = () => host.querySelector<HTMLTextAreaElement>('#ni-title')!
const editor = () => host.querySelector<HTMLElement & { editor: import('@tiptap/core').Editor }>('.ProseMirror')!.editor
const button = (name: string) => [...host.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent ?? '').trim().startsWith(name))
const click = (name: string) => act(async () => void button(name)!.click())
const typeTitle = (text: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(titleIn(), text)
    titleIn().dispatchEvent(new Event('input', { bubbles: true }))
  })
const describeIt = (text: string) => act(async () => void editor().commands.insertContent(text))
const pick = async (menu: string, value: string) => {
  await act(async () => void host.querySelector<HTMLButtonElement>(`[data-menu="ni-${menu}"]`)!.click())
  await act(async () => useMenu.getState().menu!.onPick(value))
  useMenu.setState({ menu: null, lastClosed: null })
}
const attach = async () => {
  vi.spyOn(api, 'uploadPendingFile').mockResolvedValue({ events: [], file: plan })
  vi.mocked(pickFiles).mockResolvedValueOnce([new File(['plan'], plan.name)])
  await click('Attach file')
}
const chip = (menu: string) => host.querySelector(`[data-menu="ni-${menu}"]`)!.textContent!.trim()
const project = () => host.querySelector('.ni-proj')!.textContent
const listsPlan = () => !!host.querySelector('.ni-files')?.textContent?.includes(plan.name)

const answer = () => ({ events: [], issue: { key: 'ACM-7' } }) as never

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  const base = applyEvents(EMPTY_REPLICA, events)
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUploads.setState({ items: [], held: {}, pending: {} })
  useUi.setState({ newIssue: null, dailyDay: null })
  useMenu.setState({ menu: null, lastClosed: null })
  resetToasts()
  forgetUnsent()
  setCurrentWorkspace('acme')
  toastHost = document.body.appendChild(document.createElement('div'))
  act(() => {
    toasts = createRoot(toastHost)
    toasts.render(<ToastView />)
  })
  vi.spyOn(api, 'fileGone').mockResolvedValue(false)
  vi.spyOn(api, 'removeFile').mockResolvedValue(undefined)
})
afterEach(async () => {
  await unmount()
  await act(async () => toasts.unmount())
  toastHost.remove()
  vi.restoreAllMocks()
})

describe('a new issue left half written', () => {
  const write = async () => {
    await open('p2')
    await typeTitle('Ship the draft')
    await describeIt('Keep what was typed')
    await pick('status', 'in_progress')
    await pick('epic', 'e2')
    await pick('complexity', 'deep')
    await attach()
  }

  it('is back with what was typed and picked when the dialog opens again', async () => {
    await write()
    await close()
    expect(api.removeFile).not.toHaveBeenCalled()
    await open('p2')
    expect(titleIn().value).toBe('Ship the draft')
    expect(editor().getText()).toBe('Keep what was typed')
    expect(chip('status')).toBe('In progress')
    expect(chip('epic')).toBe('Launch')
    expect(chip('complexity')).toBe('Deep')
    expect(listsPlan()).toBe(true)
  })

  it('is back with its assignee, labels and due day', async () => {
    receiveEvents([event(4, 'member.joined', { id: 'u1', name: 'Ane', short: 'Ane', kind: 'human' })])
    newIssueDraft().write({ title: 'Weekly notes', description: '', project: 'p1', epic: null, status: 'todo', assignee: 'u1', complexity: null, labels: ['launch'], extraLabels: ['launch'], due: { day: '2027-03-09', time: null }, repeat: null, files: [] })
    const label = vi.spyOn(api, 'createLabel').mockResolvedValue({ events: [] } as never)
    const create = vi.spyOn(api, 'createIssue').mockResolvedValue(answer())
    await open()
    await click('Create issue')
    // The label was made in the dialog: the server does not have it yet.
    expect(label).toHaveBeenCalledWith('launch')
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ assignee_id: 'u1', labels: ['launch'], due_date: '2027-03-09' }), expect.any(String))
  })

  it('keeps its own project when the dialog opens from another', async () => {
    await write()
    await close()
    await open('p1')
    expect(project()).toBe('Other')
    expect(chip('epic')).toBe('Launch')
  })

  it('takes the project and agent a first issue opens it for, and keeps the text', async () => {
    receiveEvents([event(4, 'member.joined', { id: 'a1', name: 'Lark', short: 'Lark', kind: 'agent' })])
    await write()
    await close()
    await act(async () => useUi.getState().openIssueFor({ project: 'p1', assignee: 'a1' }))
    await mount('p2')
    expect(titleIn().value).toBe('Ship the draft')
    expect(project()).toBe('Acme')
    expect(chip('assignee')).toBe('Lark')
    // The epic belonged to the project it was in.
    expect(chip('epic')).toBe('Epic')
  })

  it('stays under the connect sheet its assignee menu opens', async () => {
    useUi.setState({ connect: false })
    await open('p2')
    await typeTitle('Ship the draft')
    await act(async () => void host.querySelector<HTMLButtonElement>('[data-menu="ni-assignee"]')!.click())
    const last = useMenu.getState().menu!.items.at(-1)!
    expect(last.label).toBe('Connect an agent…')
    await act(async () => useMenu.getState().menu!.onPick(last.id))
    expect(useUi.getState().connect).toBe(true)
    expect(useUi.getState().newIssue).not.toBeNull()
    expect(titleIn().value).toBe('Ship the draft')
    expect(chip('assignee')).toBe('Assignee')
    useUi.setState({ connect: false })
  })

  it('takes the status of the button that opens it', async () => {
    await write()
    await close()
    await open('p2', 'backlog')
    expect(chip('status')).toBe('Backlog')
    expect(titleIn().value).toBe('Ship the draft')
  })

  it('takes the day Daily shows', async () => {
    await write()
    await close()
    useUi.setState({ dailyDay: '2027-03-09' })
    await open('p2')
    expect(chip('due')).toContain('9 Mar')
  })

  it('falls back to the page it opens from when its project is gone', async () => {
    await write()
    await close()
    await act(async () => receiveEvents([event(4, 'project.deleted', { id: 'p2' })]))
    await open('p1')
    expect(project()).toBe('Acme')
    expect(chip('epic')).toBe('Epic')
    expect(titleIn().value).toBe('Ship the draft')
  })

  it('reads the repeat rule again, so the first day it shows is not the one of the day it was written', async () => {
    const preview = (next: number) => ({ sentence: 'Every Monday', tz: 'UTC', next: [next] }) as never
    const read = vi.spyOn(api, 'previewRecurrence').mockResolvedValue(preview(Date.UTC(2027, 2, 15, 12)))
    newIssueDraft().write({ title: 'Weekly notes', description: '', project: 'p1', epic: null, status: 'todo', assignee: null, complexity: null, labels: [], extraLabels: [], due: null, repeat: { text: 'every monday', tz: null, preview: preview(Date.UTC(2027, 2, 8, 12)) }, files: [] })
    await open()
    expect(read).toHaveBeenCalledWith({ text: 'every monday' })
    expect(host.querySelector('.modal-chips')!.textContent).toContain('15 Mar')
  })

  it('is not there when nothing was written', async () => {
    await open()
    await pick('status', 'backlog')
    await typeTitle('x')
    await typeTitle('')
    await close()
    expect(newIssueDraft().read()).toBeUndefined()
    await open()
    expect(chip('status')).toBe('Todo')
    expect(button('Discard draft')).toBeUndefined()
  })

  it('can be discarded, with its files, when the dialog opens with it', async () => {
    await write()
    expect(button('Discard draft')).toBeUndefined()
    await close()
    await open('p1')
    await click('Discard draft')
    expect(titleIn().value).toBe('')
    expect(editor().getText()).toBe('')
    expect(project()).toBe('Acme')
    expect(listsPlan()).toBe(false)
    expect(button('Discard draft')).toBeUndefined()
    expect(newIssueDraft().read()).toBeUndefined()
    await typeTitle('A clean start')
    expect(newIssueDraft().read()).toMatchObject({ title: 'A clean start', project: 'p1', files: [] })
  })

  it('never comes back once the issue is made', async () => {
    const create = vi.spyOn(api, 'createIssue').mockResolvedValue(answer())
    await write()
    await click('Create issue')
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ title: 'Ship the draft', files: ['a_1'] }), expect.any(String))
    await unmount()
    expect(api.removeFile).not.toHaveBeenCalled()
    expect(newIssueDraft().read()).toBeUndefined()
    await open('p2')
    expect(titleIn().value).toBe('')
    expect(listsPlan()).toBe(false)
  })

  it('is kept when the issue could not be made', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(new TypeError('Failed to fetch'))
    await write()
    await click('Create issue')
    await close()
    expect(newIssueDraft().read()).toMatchObject({ title: 'Ship the draft', files: [{ id: 'a_1' }] })
  })

  it('is gone when a create that was on its way at a reload got there', async () => {
    await write()
    await unmount()
    useUi.setState({ newIssue: null })
    useUploads.setState({ items: [], held: {}, pending: {} })
    await act(async () => receiveEvents([event(4, 'issue.created', { project_id: 'p2', number: 1, epic_id: null, title: 'Ship the draft', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' }, 'OTH-1'), event(5, 'file.added', { ...plan, issue_key: 'OTH-1' }, 'OTH-1')]))
    await open('p2')
    expect(titleIn().value).toBe('')
    expect(api.removeFile).not.toHaveBeenCalled()
  })

  it('says a file that is gone is gone, and keeps the text', async () => {
    await write()
    await close()
    vi.mocked(api.fileGone).mockResolvedValue(true)
    await open('p2')
    expect(titleIn().value).toBe('Ship the draft')
    expect(listsPlan()).toBe(false)
    expect(host.querySelector('.draft-gone')?.textContent).toBe('plan.pdf is no longer on the server, so it was taken off. Your text is kept.')
    expect(newIssueDraft().read()).toMatchObject({ title: 'Ship the draft', files: [] })
    expect(api.removeFile).not.toHaveBeenCalled()
  })

  it('takes a file that expired off a create the server refused, so the next one goes', async () => {
    const create = vi.spyOn(api, 'createIssue').mockRejectedValueOnce(new ApiError(422, 'invalid', 'file a_1 is not one of your uploads'))
    await write()
    vi.mocked(api.fileGone).mockResolvedValue(true)
    await click('Create issue')
    expect(host.querySelector('.draft-gone')?.textContent).toContain('plan.pdf')
    // The server's words are for agents: the note is all a person needs.
    expect(said()).not.toContain('not one of your uploads')
    create.mockResolvedValue(answer())
    await click('Create issue')
    expect(create).toHaveBeenLastCalledWith(expect.not.objectContaining({ files: expect.anything() }), expect.any(String))
  })
})

describe('a refused create', () => {
  const refusal = () => new ApiError(422, 'invalid', 'file a_1 is not one of your uploads')
  const write = async () => {
    await open()
    await typeTitle('With a file')
    await attach()
  }

  it('says what the server said when its files are all there', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(refusal())
    await write()
    await click('Create issue')
    expect(said()).toContain('not one of your uploads')
    expect(host.querySelector('.draft-gone')).toBeNull()
  })

  it('says the file is gone, not what the server said, when the dialog closed before the answer', async () => {
    let refuse!: (e: unknown) => void
    vi.spyOn(api, 'createIssue').mockImplementation(() => new Promise((_, no) => (refuse = no)))
    await write()
    await click('Create issue')
    await close()
    vi.mocked(api.fileGone).mockResolvedValue(true)
    await act(async () => refuse(refusal()))
    expect(said()).toContain('plan.pdf is no longer on the server')
    expect(said()).not.toContain('not one of your uploads')
    expect(newIssueDraft().read()).toMatchObject({ title: 'With a file' })
  })
})

/** A create whose answer never comes: the page is reloaded first. */
const silent = () => new Promise<never>(() => {})
const reload = async () => {
  await unmount()
  useUi.setState({ newIssue: null })
  useUploads.setState({ items: [], held: {}, pending: {} })
}
const made = (seq: number, key: string, title: string, actor = 'u1', project = 'p1') =>
  act(async () => receiveEvents([{ ...event(seq, 'issue.created', { project_id: project, number: seq, epic_id: null, title, description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' }, key), actor }]))
const writeReview = async () => {
  await open()
  await typeTitle('Weekly review')
}
const said = () => toastHost.textContent

describe('a create that was on its way at a reload, with no files', () => {
  it('is not offered again once the issue is there', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await writeReview()
    await click('Create issue')
    await reload()
    await made(4, 'ACM-4', 'Weekly review')
    await open()
    expect(titleIn().value).toBe('')
    expect(newIssueDraft().read()).toBeUndefined()
  })

  it('keeps the draft when the issue of that title was there before, or is not mine, or is of another project', async () => {
    await made(4, 'ACM-4', 'Weekly review')
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await writeReview()
    await click('Create issue')
    await reload()
    await made(5, 'ACM-5', 'Weekly review', 'u2')
    await made(6, 'OTH-6', 'Weekly review', 'u1', 'p2')
    await open()
    expect(titleIn().value).toBe('Weekly review')
  })

  it('is dropped under an open dialog, when the issue arrives late and nothing was changed', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await writeReview()
    await click('Create issue')
    await reload()
    await open()
    expect(titleIn().value).toBe('Weekly review')
    await made(4, 'ACM-4', 'Weekly review')
    expect(titleIn().value).toBe('')
    expect(said()).toContain('ACM-4 was already created')
    expect(newIssueDraft().read()).toBeUndefined()
  })

  it('stays under a dialog that was changed', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await writeReview()
    await click('Create issue')
    await reload()
    await open()
    await pick('complexity', 'deep')
    await made(4, 'ACM-4', 'Weekly review')
    expect(titleIn().value).toBe('Weekly review')
    expect(chip('complexity')).toBe('Deep')
  })

  it('is not offered again when only the answer was lost', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(new TypeError('Failed to fetch'))
    await writeReview()
    await click('Create issue')
    await close()
    await made(4, 'ACM-4', 'Weekly review')
    await open()
    expect(titleIn().value).toBe('')
  })

  it('keeps the draft of a create the server refused, whatever is made later', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(new ApiError(422, 'invalid', 'no'))
    await writeReview()
    await click('Create issue')
    await close()
    await made(4, 'ACM-4', 'Weekly review')
    await open()
    expect(titleIn().value).toBe('Weekly review')
  })

  it('keeps what was written after the create went out', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await writeReview()
    await click('Create issue')
    await describeIt('And one more thing')
    await reload()
    await made(4, 'ACM-4', 'Weekly review')
    await open()
    expect(editor().getText()).toBe('And one more thing')
  })

  it('says nothing of the sort when this dialog makes it on a second try', async () => {
    const create = vi.spyOn(api, 'createIssue').mockRejectedValueOnce(new TypeError('Failed to fetch'))
    await writeReview()
    await click('Create issue')
    await close()
    await open()
    create.mockResolvedValue({ events: [{ ...event(4, 'issue.created', { project_id: 'p1', number: 4, epic_id: null, title: 'Weekly review', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' }, 'ACM-7') }], issue: { key: 'ACM-7' } } as never)
    await click('Create issue')
    expect(said()).toContain('ACM-7 created')
    expect(said()).not.toContain('already')
  })

  it('does the same for a recurring issue', async () => {
    const preview = { sentence: 'Every Monday', tz: 'UTC', next: [Date.UTC(2027, 2, 8, 12)] } as never
    vi.spyOn(api, 'previewRecurrence').mockResolvedValue(preview)
    vi.spyOn(api, 'createRecurrence').mockImplementation(silent)
    newIssueDraft().write({ title: 'Weekly review', description: '', project: 'p1', epic: null, status: 'todo', assignee: null, complexity: null, labels: [], extraLabels: [], due: null, repeat: { text: 'every monday', tz: null, preview }, files: [] })
    await open()
    await click('Create recurring issue')
    await reload()
    const template = { title: 'Weekly review', description: '', labels: [], assignee_id: null, epic_id: null, complexity: null }
    await act(async () => receiveEvents([event(4, 'recurrence.created', { id: 'r1', project_id: 'p1', text: 'every monday', rule: '', rule_kind: 'rrule', sentence: 'Every Monday', tz: 'UTC', starts_at: 0, template, paused: false, maker_id: 'u1', created_at: 4000, updated_at: 4000 })]))
    await open()
    expect(titleIn().value).toBe('')
    expect(newIssueDraft().read()).toBeUndefined()
  })
})

describe('the key a create is sent with (law 40)', () => {
  const lost = () => new TypeError('Failed to fetch')
  const keys = (create: { mock: { calls: unknown[][] } }, at = 1) => create.mock.calls.map((c) => c[at])

  it('is the same for a second try, also after a reload', async () => {
    const create = vi.spyOn(api, 'createIssue').mockRejectedValue(lost())
    await writeReview()
    await describeIt('| a | b |')
    await attach()
    await click('Create issue')
    await click('Create issue')
    await reload()
    await open()
    await click('Create issue')
    const [first, ...again] = keys(create)
    expect(first).toEqual(expect.any(String))
    expect(again).toEqual([first, first])
  })

  it('is a new one once anything of the create has changed, not only its words', async () => {
    const create = vi.spyOn(api, 'createIssue').mockRejectedValue(lost())
    await writeReview()
    await click('Create issue')
    await pick('complexity', 'deep')
    await click('Create issue')
    const [first, second] = keys(create)
    expect(second).not.toBe(first)
  })

  it.each([
    ['made', async () => {}],
    ['discarded', async () => (await close(), await open(), await click('Discard draft'))],
  ])('is forgotten once the issue is %s', async (how, end) => {
    const create = vi.spyOn(api, 'createIssue')
    if (how === 'made') create.mockResolvedValue(answer())
    else create.mockRejectedValue(lost())
    await writeReview()
    await click('Create issue')
    await end()
    await reload()
    await writeReview()
    await click('Create issue')
    const [first, second] = keys(create)
    expect(second).not.toBe(first)
  })

  it('is kept for a recurring issue too', async () => {
    const preview = { sentence: 'Every Monday', tz: 'UTC', next: [Date.UTC(2027, 2, 8, 12)] } as never
    vi.spyOn(api, 'previewRecurrence').mockResolvedValue(preview)
    const create = vi.spyOn(api, 'createRecurrence').mockRejectedValue(lost())
    newIssueDraft().write({ title: 'Weekly review', description: '', project: 'p1', epic: null, status: 'todo', assignee: null, complexity: null, labels: [], extraLabels: [], due: null, repeat: { text: 'every monday', tz: null, preview }, files: [] })
    await open()
    await click('Create recurring issue')
    await reload()
    await open()
    await click('Create recurring issue')
    const [first, second] = keys(create, 2)
    expect(first).toEqual(expect.any(String))
    expect(second).toBe(first)
  })
})

describe('a discarded draft', () => {
  const discardOld = async () => {
    await open('p2')
    await typeTitle('Ship the draft')
    await describeIt('Keep what was typed')
    await pick('complexity', 'deep')
    await attach()
    await close()
    await open('p2')
    await click('Discard draft')
  }
  const undo = () => act(async () => [...toastHost.querySelectorAll('button')].find((b) => b.textContent?.trim().endsWith('Undo'))!.click())
  const gone = () => act(async () => dismissToast(lastToast()!.id))
  const restored = () => {
    expect(titleIn().value).toBe('Ship the draft')
    expect(editor().getText()).toBe('Keep what was typed')
    expect(chip('complexity')).toBe('Deep')
    expect(listsPlan()).toBe(true)
  }

  it('comes back into the dialog with Undo', async () => {
    await discardOld()
    expect(said()).toContain('Draft discarded')
    await undo()
    restored()
    expect(button('Discard draft')).toBeDefined()
    expect(newIssueDraft().read()).toMatchObject({ title: 'Ship the draft', files: [{ id: 'a_1' }] })
    await close()
    expect(api.removeFile).not.toHaveBeenCalled()
  })

  it('is there for the next New issue when Undo is pressed after the dialog closed', async () => {
    await discardOld()
    await close()
    expect(api.removeFile).not.toHaveBeenCalled()
    await undo()
    await open('p1')
    restored()
    expect(project()).toBe('Other')
  })

  it('keeps its files until the toast is gone without an Undo', async () => {
    await discardOld()
    await close()
    expect(api.removeFile).not.toHaveBeenCalled()
    await gone()
    expect(api.removeFile).toHaveBeenCalledWith('a_1')
  })

  it('stays through another message, and is over when newer offers take its room', async () => {
    await discardOld()
    await act(async () => void showToast('Copied'))
    expect(api.removeFile).not.toHaveBeenCalled()
    expect(said()).toContain('Undo')
    await act(async () => ['one', 'two', 'three'].forEach((m) => showToast(m, 'check', () => {})))
    expect(api.removeFile).toHaveBeenCalledExactlyOnceWith('a_1')
    expect(useToast.getState().toasts.filter((t) => !t.leaving).map((t) => t.message)).toEqual(['one', 'two', 'three'])
  })

  it('is no longer offered once a create goes out, which would take it along', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await discardOld()
    await typeTitle('A new thought')
    await click('Create issue')
    expect(lastToast()).toBeNull()
    expect(api.removeFile).toHaveBeenCalledWith('a_1')
  })

  // Two offers for the one slot: a create would end one, and the other would pour its draft into what is being sent.
  it('is the only one offered after a second discard, and a create ends it', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await discardOld()
    await typeTitle('A second thought')
    await close()
    await open('p2')
    await click('Discard draft')
    expect(useToast.getState().toasts.filter((t) => !t.leaving).map((t) => t.message)).toEqual(['Draft discarded'])
    expect(api.removeFile).toHaveBeenCalledExactlyOnceWith('a_1')
    await undo()
    expect(titleIn().value).toBe('A second thought')
    await close()
    await open('p2')
    await click('Discard draft')
    await typeTitle('A third')
    await click('Create issue')
    expect(lastToast()).toBeNull()
  })

  it('does not take away what was typed since', async () => {
    await discardOld()
    await typeTitle('A new thought')
    await describeIt('With its own words')
    await undo()
    expect(titleIn().value).toBe('Ship the draft')
    expect(editor().getText({ blockSeparator: ' | ' })).toBe('Keep what was typed | A new thought | With its own words')
    expect(listsPlan()).toBe(true)
  })

  it('does not take away what was typed since in a dialog that closed again', async () => {
    await discardOld()
    await typeTitle('A new thought')
    await close()
    await undo()
    expect(newIssueDraft().read()).toMatchObject({ title: 'Ship the draft', description: 'Keep what was typed\n\nA new thought' })
  })

  it('never comes back after a sign-out, and its files go with the sign-out', async () => {
    await discardOld()
    await close()
    await act(async () => deleteDraftFiles())
    expect(api.removeFile).toHaveBeenCalledWith('a_1', { quiet401: true })
    const press = lastToast()!.undo!
    await act(async () => forgetUnsent())
    await act(async () => press())
    expect(newIssueDraft().read()).toBeUndefined()
    expect(lastToast()).toBeNull()
    expect(api.removeFile).toHaveBeenCalledTimes(1)
  })
})

// ZIR-309: closing the dialog must not delete what a create still on its way names.
describe('a create still on its way when the dialog goes', () => {
  const shot: IssueFile = { ...plan, id: 'a_2', name: 'shot.png', type: 'image/png' }
  const leaving = {
    Escape: async () => {
      await act(async () => void document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })))
      await unmount()
    },
    // The shell closes the dialog when the page changes.
    'a navigation': close,
    // The shell goes first, then the workspace is left.
    'a workspace switch': async () => {
      await unmount()
      await act(async () => {
        leave()
        setCurrentWorkspace('zed')
      })
      useUi.setState({ newIssue: null })
    },
  }

  for (const [how, go] of Object.entries(leaving))
    for (const [what, file, inline] of [['an attached file', plan, false], ['a picture in the text', shot, true]] as const)
      it(`keeps ${what} through ${how}`, async () => {
        let answered!: (v: never) => void
        const create = vi.spyOn(api, 'createIssue').mockImplementation(() => new Promise((done) => (answered = done)))
        newIssueDraft().write({ title: 'With a file', description: inline ? `![${file.name}](/api/files/${file.id}/file)` : '', project: 'p1', epic: null, status: 'todo', assignee: null, complexity: null, labels: [], extraLabels: [], due: null, repeat: null, files: [{ ...file, scope: '', inline }] })
        await open()
        await click('Create issue')
        await go()
        expect(create).toHaveBeenCalledWith(expect.objectContaining({ files: [file.id] }), expect.any(String))
        expect(api.removeFile).not.toHaveBeenCalled()
        await act(async () => answered(answer()))
        expect(api.removeFile).not.toHaveBeenCalled()
        expect(useUploads.getState().pending).toEqual({})
      })

  it('keeps the file when New issue is opened and closed again before the answer', async () => {
    let answered!: (v: never) => void
    vi.spyOn(api, 'createIssue').mockImplementation(() => new Promise((done) => (answered = done)))
    await open()
    await typeTitle('With a file')
    await attach()
    await click('Create issue')
    await close()
    await open()
    await close()
    await act(async () => answered(answer()))
    expect(api.removeFile).not.toHaveBeenCalled()
    expect(newIssueDraft().read()).toBeUndefined()
  })
})

// Whatever asks for it: a create on its way must find the files it names.
describe('a file a create on its way names', () => {
  /** What the client really asks of the server, with the create unanswered. */
  const createHeld = async (id: string) => {
    vi.mocked(api.removeFile).mockRestore()
    const requests = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }))
    let answered!: (v: never) => void
    let refused!: (e: unknown) => void
    vi.spyOn(api, 'createIssue').mockImplementation(() => new Promise((done, fail) => ((answered = done), (refused = fail))))
    newIssueDraft().write({ title: 'With a file', description: '', project: 'p1', epic: null, status: 'todo', assignee: null, complexity: null, labels: [], extraLabels: [], due: null, repeat: null, files: [{ ...plan, id, scope: '', inline: false }] })
    await open()
    await click('Create issue')
    await close()
    await open()
    return {
      deletes: () => requests.mock.calls.filter(([, init]) => init?.method === 'DELETE').map(([url]) => String(url)),
      answer: () => act(async () => answered(answer())),
      refuse: () => act(async () => refused(new ApiError(422, 'invalid', 'no'))),
    }
  }
  const discard = async () => {
    await click('Discard draft')
    await act(async () => dismissToast(lastToast()!.id))
  }

  it('is not deleted by Discard draft and its toast running out, also after the answer', async () => {
    const create = await createHeld('a_held1')
    await discard()
    expect(create.deletes()).toEqual([])
    await create.answer()
    expect(create.deletes()).toEqual([])
  })

  it('is not deleted by removing it', async () => {
    const create = await createHeld('a_held2')
    await click(`Remove ${plan.name}`)
    expect(listsPlan()).toBe(false)
    await close()
    expect(create.deletes()).toEqual([])
  })

  it('is not deleted by a sign-out', async () => {
    const create = await createHeld('a_held3')
    await act(async () => deleteDraftFiles())
    expect(create.deletes()).toEqual([])
  })

  it('is deleted again once the server has refused the create', async () => {
    const create = await createHeld('a_held4')
    await create.refuse()
    await discard()
    expect(create.deletes()).toEqual([expect.stringContaining('/api/files/a_held4')])
  })
})

describe('the Waiting prompt over a draft', () => {
  afterEach(() => dismissWaitingAsk())
  const note = () => host.querySelector<HTMLInputElement>(`input[aria-label="${WAITING_QUESTION}"]`)
  const answerPrompt = async (text: string) => {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(note()!, text)
      note()!.dispatchEvent(new Event('input', { bubbles: true }))
    })
    await act(async () => void note()!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true })))
  }
  const write = async () => {
    await open('p1', 'waiting')
    await typeTitle('Weekly review')
  }

  it('is not a create: opening and closing it notes nothing on the draft', async () => {
    const create = vi.spyOn(api, 'createIssue')
    await write()
    await click('Create issue')
    expect(note()).not.toBeNull()
    expect(newIssueDraft().read()!.creating).toBeUndefined()
    await act(async () => dismissWaitingAsk())
    expect(titleIn().value).toBe('Weekly review')
    await close()
    expect(newIssueDraft().read()).toMatchObject({ title: 'Weekly review', status: 'waiting' })
    expect(newIssueDraft().read()!.creating).toBeUndefined()
    expect(create).not.toHaveBeenCalled()
  })

  it('leaves the Undo of a discard until the create goes out', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await write()
    await close()
    await open('p1', 'waiting')
    await click('Discard draft')
    await typeTitle('Another')
    await click('Create issue')
    expect(lastToast()?.undo).toBeDefined()
    await answerPrompt('legal')
    expect(lastToast()).toBeNull()
    expect(newIssueDraft().read()!.creating).toMatchObject({ title: 'Another' })
  })

  it('keeps the draft of a create refused for its note', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(new ApiError(422, 'invalid', 'a create in waiting needs a note'))
    await write()
    await click('Create issue')
    await answerPrompt('legal')
    await close()
    expect(newIssueDraft().read()).toMatchObject({ title: 'Weekly review' })
    expect(newIssueDraft().read()!.creating).toBeUndefined()
  })

  it('closes when the issue of an earlier create arrives under it', async () => {
    vi.spyOn(api, 'createIssue').mockImplementation(silent)
    await write()
    await click('Create issue')
    await answerPrompt('legal')
    await reload()
    await open()
    await click('Create issue')
    expect(note()).not.toBeNull()
    await made(4, 'ACM-4', 'Weekly review')
    expect(useWaitingAsk.getState().ask).toBeNull()
    expect(titleIn().value).toBe('')
  })
})
