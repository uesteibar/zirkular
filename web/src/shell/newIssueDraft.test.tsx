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
import { useToast } from '../ui/toast'
import { forgetUnsent, newIssueDraft } from '../views/unsent'
import { NewIssue } from './NewIssue'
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
let host: HTMLElement
/** Open the dialog from the page of a project, as its button does. */
const open = async (project = 'p1', status?: Status) => {
  useUi.getState().openNewIssue(status)
  await act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <StrictMode>
        <MemoryRouter initialEntries={[`/acme/project/${project}`]}>
          <NewIssue />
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

const titleIn = () => host.querySelector<HTMLInputElement>('#ni-title')!
const editor = () => host.querySelector<HTMLElement & { editor: import('@tiptap/core').Editor }>('.ProseMirror')!.editor
const button = (name: string) => [...host.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent ?? '').trim().startsWith(name))
const click = (name: string) => act(async () => void button(name)!.click())
const typeTitle = (text: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(titleIn(), text)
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
  useToast.setState({ toast: null })
  forgetUnsent()
  setCurrentWorkspace('acme')
  vi.spyOn(api, 'fileGone').mockResolvedValue(false)
  vi.spyOn(api, 'removeFile').mockResolvedValue(undefined)
})
afterEach(async () => {
  await unmount()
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
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ assignee_id: 'u1', labels: ['launch'], due_date: '2027-03-09' }))
  })

  it('keeps its own project when the dialog opens from another', async () => {
    await write()
    await close()
    await open('p1')
    expect(project()).toBe('Other')
    expect(chip('epic')).toBe('Launch')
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
    expect(api.removeFile).toHaveBeenCalledWith('a_1')
    expect(newIssueDraft().read()).toBeUndefined()
    await typeTitle('A clean start')
    expect(newIssueDraft().read()).toMatchObject({ title: 'A clean start', project: 'p1', files: [] })
  })

  it('never comes back once the issue is made', async () => {
    const create = vi.spyOn(api, 'createIssue').mockResolvedValue(answer())
    await write()
    await click('Create issue')
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ title: 'Ship the draft', files: ['a_1'] }))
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
    create.mockResolvedValue(answer())
    await click('Create issue')
    expect(create).toHaveBeenLastCalledWith(expect.not.objectContaining({ files: expect.anything() }))
  })
})
