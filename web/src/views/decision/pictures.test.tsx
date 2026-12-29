// @vitest-environment jsdom
import type { Editor } from '@tiptap/core'
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../../api'
import { useUploads } from '../../replica/fileActions'
import { visibleFiles } from '../../replica/files'
import { applyEvents } from '../../replica/reducer'
import { receiveEvents, useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type AgentRequest, type AnswerDraft, type IssueFile, type LogEvent } from '../../replica/types'
import { useSession } from '../../session'
import { setCurrentWorkspace } from '../../shell/workspace'
import { pickFiles } from '../../ui/pickFiles'
import { pressToast, resetToasts } from '../../ui/toast'
import { lastToast } from '../../ui/toast.testkit'
import CommentBox from '../CommentBox'
import { keyGuard } from '../keyGuard'
import { AgendaDetail } from '../inboxGroup/Agenda'
import { answerLine } from '../inboxReceipt'
import { answerSummary } from '../requestGroups'
import { AnswerText } from '../requests'
import { forgetUnsent } from '../unsent'
import { AnsweredView } from './answered'
import { DecisionBody } from './Detail'
import { forgetDrafts, summarize } from './draft'

vi.mock('../../ui/pickFiles', () => ({ pickFiles: vi.fn(async () => []) }))

const issue = (seq: number, key: string): LogEvent => ({
  seq,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: key,
  payload: { project_id: 'p1', number: seq, epic_id: null, title: key, description: '', status: 'todo', assignee_id: null, labels: [], rank: `V${seq}` },
})
const asking = (seq: number, id: string, issue_key: string, blocks: unknown[]): LogEvent => ({
  seq,
  at: 2_000,
  actor: 'a1',
  kind: 'request.created',
  issue_key,
  payload: { id, to: 'u1', title: `Question ${id}`, blocks },
})
const choice = { type: 'choice', id: 'db', options: [{ id: 'pg', label: 'Postgres', recommended: true }, { id: 'sq', label: 'SQLite' }] }
const events = [
  issue(1, 'ACM-1'),
  issue(2, 'ACM-2'),
  asking(3, 'text', 'ACM-1', [{ type: 'free_text', id: 'why' }]),
  asking(4, 'pick', 'ACM-2', [choice]),
  asking(5, 'go', 'ACM-1', [{ type: 'approval', id: 'ok' }]),
  asking(6, 'look', 'ACM-1', [{ type: 'image', attachment: 'a_f1', caption: 'One' }, choice, { type: 'free_text', id: 'why' }]),
]

const file = (n: number, over: Partial<IssueFile> = {}): IssueFile => ({ id: `a_${n}`, issue_key: 'ACM-1', name: `shot ${n}.png`, size: 4, type: 'image/png', sha256: 'x', by: 'u1', at: 3_000, ...over }) as IssueFile
const shown = (n: number) => `![shot ${n}.png](/api/files/a_${n}/shot%20${n}.png)`
const png = (n = 1) => new File(['x'], `shot ${n}.png`, { type: 'image/png' })

if (!('isContentEditable' in HTMLElement.prototype))
  Object.defineProperty(HTMLElement.prototype, 'isContentEditable', {
    get(this: HTMLElement) {
      return !!this.closest('[contenteditable="true"]')
    },
  })

let root: Root
let host: HTMLElement
let sent: AnswerDraft[]
let seq: number
/** The uploads the server has not answered yet, in order. */
let going: { key: string; done: (over?: Partial<IssueFile>) => Promise<void>; fail: (e: Error) => Promise<void> }[]

const request = (id: string) => useReplica.getState().view.requests[id]!
const show = (node: React.ReactNode) =>
  act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(<MemoryRouter>{node}</MemoryRouter>)
  })
const mount = (id: string) => show(<DecisionBody r={request(id)} phone={false} remember />)
const leave = () => act(async () => (root.unmount(), host.remove()))

type View = HTMLElement & { editor: Editor }
const field = (within: ParentNode = host) => within.querySelector<View>('.ProseMirror')!
const type = (text: string) => act(async () => void field().editor.commands.insertContent(text))
const press = (key: string, held: KeyboardEventInit = {}, on: Element = document.body) =>
  act(async () => void on.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...held })))
const send = () => press('Enter', { metaKey: true })
const paste = (files: File[], into = field()) =>
  act(async () => void into.dispatchEvent(Object.assign(new Event('paste', { bubbles: true, cancelable: true }), { clipboardData: { getData: () => '', files } })))
const button = (label: string) => [...document.querySelectorAll('button')].find((b) => b.textContent!.trim().startsWith(label) || b.getAttribute('aria-label') === label)
const click = (label: string) => act(async () => button(label)!.click())
const pictures = (within: ParentNode = host) => [...within.querySelectorAll('.ProseMirror img.md-file-img')].map((i) => i.getAttribute('alt'))
const why = (text: string) => ({ values: { why: { type: 'free_text', text } } })
const listed = (key = 'ACM-1') => visibleFiles(useReplica.getState().view.files, key, useUploads.getState().held).map((f) => f.id)
/** The log says the request was answered with `body`, or withdrawn. */
const settles = (id: string, kind: string, body: object = {}) =>
  act(async () => {
    useReplica.setState({ overlays: [] })
    receiveEvents([...useReplica.getState().held, { seq: ++seq, at: 9_000, actor: 'u1', kind, issue_key: request(id).issue_key, payload: { id, ...body } }])
  })

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  Element.prototype.scrollIntoView = () => {}
  const base = applyEvents(EMPTY_REPLICA, events)
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready', live: true, caughtUp: true })
  useUploads.setState({ items: [], held: {}, pending: {} })
  useSession.setState({ member: { id: 'u1' } as Member })
  setCurrentWorkspace('acme')
  resetToasts()
  keyGuard.focusMoved(Number.NEGATIVE_INFINITY)
  forgetUnsent()
  forgetDrafts()
  sent = []
  going = []
  seq = 100
  vi.spyOn(api, 'answer').mockImplementation(async (_id, body) => (sent.push(body), { events: [] }))
  vi.spyOn(api, 'removeFile').mockResolvedValue(undefined)
  vi.spyOn(api, 'uploadFile').mockImplementation(
    (key) =>
      new Promise((resolve, reject) => {
        const n = going.length + 1
        const settled = () => act(async () => void (await new Promise((r) => setTimeout(r))))
        going.push({
          key,
          done: (over) => {
            const up = file(n, { issue_key: key, ...over })
            resolve({ file: up, events: [{ seq: ++seq, at: 3_000, actor: 'u1', kind: 'file.added', issue_key: key, payload: up }] })
            return settled()
          },
          fail: (e) => (reject(e), settled()),
        })
      }),
  )
})
afterEach(async () => {
  if (host?.isConnected) await leave()
  await new Promise((resolve) => requestAnimationFrame(resolve))
  vi.restoreAllMocks()
})

describe('a picture in an answer', () => {
  it('alone is an answer: it goes to the issue of its request, shows, and is sent as Markdown once it is up', async () => {
    await mount('text')
    await paste([png()])
    expect(going.map((g) => g.key)).toEqual(['ACM-1'])
    await send()
    expect(sent).toEqual([])
    expect(button('Send')!.disabled).toBe(true)
    expect(host.querySelector('.rq-sum')!.textContent).toBe('Uploading…')

    await going[0]!.done()
    expect(pictures()).toEqual(['shot 1.png'])
    await send()
    expect(sent).toEqual([why(shown(1))])
  })

  it('as own words replaces the choices, and a pick sends nothing while it is on its way', async () => {
    vi.mocked(pickFiles).mockResolvedValueOnce([png(1), png(2)])
    await mount('pick')
    await press('w')
    await click('Attach picture')
    await press('1')
    expect(sent).toEqual([])
    await going[1]!.done()
    await going[0]!.done()
    expect(going.map((g) => g.key)).toEqual(['ACM-2', 'ACM-2'])
    expect(host.querySelector('.rq-words-hint')!.textContent).toBe('Your words replace the choices above.')
    await send()
    expect(sent).toEqual([{ words: `${shown(1)}${shown(2)}` }])
  })

  it('goes with an approval as its note, which waits for it', async () => {
    await mount('go')
    await press('w')
    await paste([png()])
    await press('a')
    await click('Approve')
    expect(sent).toEqual([])
    await going[0]!.done()
    await click('Approve')
    expect(sent).toEqual([{ values: { ok: { type: 'approval', approved: true, note: shown(1) } } }])
  })

  it('is no business of the comment box of the same issue', async () => {
    await show(
      <>
        <DecisionBody r={request('text')} phone={false} remember />
        <CommentBox issueKey="ACM-1" />
      </>,
    )
    await paste([png()])
    expect([...host.querySelectorAll('.composer-files')].map((l) => l.getAttribute('aria-label'))).toEqual(['Pictures for this answer'])
    await click('Cancel shot 1.png')
    await going[0]!.fail(new ApiError(0, 'aborted', 'Aborted'))
    expect(host.querySelector('.uploading')).toBeNull()
    expect(lastToast()).toBeFalsy()
  })
})

describe('a file that does not get in', () => {
  it('is refused before it is uploaded when it is no picture or video', async () => {
    await mount('text')
    await type('See this')
    await paste([new File(['x'], 'plan.pdf', { type: 'application/pdf' })])
    expect(api.uploadFile).not.toHaveBeenCalled()
    expect(lastToast()?.message).toBe('plan.pdf was not added. An answer takes only pictures and videos the app can show')
    expect(field().editor.getText()).toBe('See this')
  })

  it('is taken off the issue when the server says it is something else', async () => {
    await mount('text')
    await paste([png()])
    await going[0]!.done({ type: 'text/plain' })
    expect(api.removeFile).toHaveBeenCalledWith('a_1', expect.anything())
    expect(lastToast()?.message).toContain('shot 1.png was not added')
    expect(host.querySelector('.uploading')).toBeNull()
  })

  it('says so when the upload fails, and the text stays', async () => {
    await mount('text')
    await type('See this')
    await paste([png()])
    await going[0]!.fail(new Error('The server is not reachable'))
    expect(lastToast()?.message).toBe('The server is not reachable')
    await send()
    expect(sent).toEqual([why('See this')])
  })
})

describe('a picture that arrives late', () => {
  it('is in the answer of the request that was left meanwhile, and in no other', async () => {
    await mount('text')
    await type('See this')
    await paste([png()])
    await leave()
    await mount('pick')
    await going[0]!.done()
    expect(host.querySelector('.ProseMirror')).toBeNull()
    await leave()
    await mount('text')
    expect(pictures()).toEqual(['shot 1.png'])
    await send()
    expect(sent).toEqual([why(`See this\n\n${shown(1)}`)])
  })

  it('goes after what is being written, and the caret stays', async () => {
    await mount('text')
    await type('See this')
    await paste([png()])
    await leave()
    await mount('text')
    expect(button('Send')!.disabled).toBe(true)
    await act(async () => void field().editor.commands.setTextSelection(4))
    await going[0]!.done()
    expect(field().editor.state.selection.from).toBe(4)
    expect(pictures()).toEqual(['shot 1.png'])
  })

  it('is kept when the viewer it was put in is closed, and when the text is changed there', async () => {
    await mount('look')
    await press('w')
    const words = () => [...host.querySelectorAll<View>('.ProseMirror')].at(-1)!
    const dock = () => [...document.querySelectorAll<View>('.rq-viewer .ProseMirror')].at(-1)!
    // One from the page, with the text changed in the viewer meanwhile.
    await paste([png(1)], words())
    await press('f')
    await act(async () => void dock().editor.commands.insertContent('Look'))
    await going[0]!.done()
    // One from the viewer, closed before it is up.
    await paste([png(2)], dock())
    await press('Escape')
    // An editor that left the page is gone a moment later.
    await act(async () => void (await new Promise((r) => setTimeout(r, 10))))
    await going[1]!.done()
    await send()
    expect(sent).toEqual([{ words: `Look\n\n${shown(1)}\n\n${shown(2)}` }])
  })

  it('says that the request was closed meanwhile, and stays on the issue', async () => {
    await mount('text')
    await paste([png()])
    await leave()
    await settles('text', 'request.resolved', { outcome: 'withdrawn' })
    await going[0]!.done()
    expect(listed()).toEqual(['a_1'])
    expect(api.removeFile).not.toHaveBeenCalled()
    expect(lastToast()?.message).toBe('shot 1.png was not added. The request is closed')
  })
})

describe('a picture that is up', () => {
  it('is a file of the issue at once, and stays when it is taken out of the text and the request is left', async () => {
    await mount('text')
    await paste([png()])
    await going[0]!.done()
    expect(listed()).toEqual(['a_1'])
    await act(async () => void field().editor.commands.clearContent(true))
    await leave()
    expect(listed()).toEqual(['a_1'])
    expect(api.removeFile).not.toHaveBeenCalled()
  })

  it('comes back with an Undo', async () => {
    vi.spyOn(api, 'reopenRequest').mockResolvedValue({ events: [] } as never)
    await mount('text')
    await paste([png()])
    await going[0]!.done()
    await send()
    await leave()
    await act(async () => pressToast(lastToast()!))
    await mount('text')
    expect(pictures()).toEqual(['shot 1.png'])
  })
})

describe('the keys of the inbox', () => {
  it('leave the answer alone while a picture of it is open larger', async () => {
    await mount('go')
    await press('w')
    await paste([png()])
    await going[0]!.done()
    await act(async () => host.querySelector<HTMLButtonElement>('.md-file-btn')!.click())
    await press('a')
    await send()
    expect(sent).toEqual([])
    await press('Escape')
    await press('a')
    expect(sent).toHaveLength(1)
  })

  it('do not take the recommendation of a group while a picture of the answer is open larger', async () => {
    await show(<AgendaDetail g={{ kind: 'group', id: 'g1', issue_key: 'ACM-2', requests: ['pick', 'text'].map(request) } as never} onAllSent={() => {}} onEdge={() => {}} />)
    await press('w')
    await paste([png()])
    await going[0]!.done()
    await act(async () => host.querySelector<HTMLButtonElement>('.md-file-btn')!.click())
    await press('Enter')
    await press('1')
    expect(api.answer).not.toHaveBeenCalled()
    await press('Escape')
    await press('Enter')
    expect(vi.mocked(api.answer).mock.calls.map(([id]) => id)).toEqual(['pick'])
  })

  it('and "Accept recommended" pass over a line of a group whose picture is on its way', async () => {
    const more = applyEvents(useReplica.getState().base, [asking(7, 'pick2', 'ACM-2', [choice])])
    useReplica.setState({ base: more, view: more })
    await show(<AgendaDetail g={{ kind: 'group', id: 'g1', issue_key: 'ACM-2', requests: ['pick', 'pick2'].map(request) } as never} onAllSent={() => {}} onEdge={() => {}} />)
    await press('w')
    await paste([png()])
    await press('Enter')
    await click('Accept')
    expect(vi.mocked(api.answer).mock.calls.map(([id]) => id)).toEqual(['pick2'])
  })
})

describe('a sent answer with a picture', () => {
  const answered = (id: string, answer: AnswerDraft): AgentRequest => ({ ...request(id), state: 'answered', answer: { ...answer, by: 'u1', at: 3_000 } })

  it('shows it in full, and its name where it is a line', async () => {
    const up = file(1)
    useReplica.setState((s) => ({ view: { ...s.view, files: { a_1: up } } }))
    const r = answered('pick', { words: shown(1) })
    await show(
      <>
        <AnsweredView r={r} a={r.answer!} />
        <AnswerText r={r} />
      </>,
    )
    expect([...host.querySelectorAll('img.md-file-img')].map((i) => i.getAttribute('src'))).toEqual(['/api/files/a_1/shot%201.png', '/api/files/a_1/shot%201.png'])
    expect([summarize(r, r.answer!), answerSummary(r), answerLine(r, r.answer!)]).toEqual(['shot 1.png', 'shot 1.png', 'shot 1.png'])
    expect(answerSummary(answered('pick', { words: `Like **this**:\n\n${shown(1)}` }))).toBe('Like this:')
    expect(answerSummary(answered('pick', { words: `Like this:${shown(1)}or not` }))).toBe('Like this: shot 1.png or not')
    expect(answerSummary(answered('pick', { words: '![](/api/files/a_1/x.png)' }))).toBe('Picture')
  })
})
