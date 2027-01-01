// @vitest-environment jsdom
import { act, StrictMode, useLayoutEffect } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { applyEvents } from '../replica/reducer'
import { createIssue } from '../replica/actions'
import { createRecurrence } from '../replica/recurrenceActions'
import { useUploads } from '../replica/fileActions'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { setCurrentWorkspace } from '../shell/workspace'
import { pickFiles } from '../ui/pickFiles'
import { dismissButtons, resetToasts, showToast, useToast } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { BundleCard } from './BundleCard'
import CommentBox from './CommentBox'
import { AgendaDetail } from './inboxGroup/Agenda'
import { useFlow, type Flow } from './decision/flow'
import { sendAnswer } from './decision/send'
import { useReply } from './replyTarget'
import { commentDraft, forgetUnsent } from './unsent'

vi.mock('../ui/pickFiles', () => ({ pickFiles: vi.fn(async () => []) }))

const events: LogEvent[] = [
  {
    seq: 1,
    at: 1_000,
    actor: 'u1',
    kind: 'issue.created',
    issue_key: 'ACM-1',
    payload: { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
  },
  { seq: 2, at: 2_000, actor: 'a1', kind: 'request.created', issue_key: 'ACM-1', payload: { id: 'r1', to: 'u1', title: 'Why?', blocks: [{ type: 'free_text', id: 'why' }] } },
  { seq: 3, at: 2_000, actor: 'a1', kind: 'request.created', issue_key: 'ACM-1', payload: { id: 'r2', to: 'u1', title: 'When?', blocks: [{ type: 'free_text', id: 'when' }] } },
]

const plan = { id: 'a_1', issue_key: 'ACM-1', name: 'plan.pdf', size: 4, type: 'application/pdf', sha256: 'x', by: 'u1', at: 3_000 }
const added: LogEvent = { seq: 4, at: 3_000, actor: 'u1', kind: 'file.added', issue_key: 'ACM-1', payload: plan }

let root: Root
let host: HTMLElement
const mount = (node: React.ReactNode) =>
  act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(<MemoryRouter>{node}</MemoryRouter>)
  })
const unmount = () => act(async () => (root.unmount(), host.remove()))

const editor = () => host.querySelector<HTMLElement & { editor: import('@tiptap/core').Editor }>('.ProseMirror')!.editor
const type = (text: string) => act(async () => void editor().commands.insertContent(text))
const send = () => act(async () => void host.querySelector<HTMLButtonElement>('button[aria-label="Send"], button.send, .composer-row > button:last-child')!.click())
const boxText = () => editor().getText()

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  const base = applyEvents(EMPTY_REPLICA, events)
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  resetToasts()
  forgetUnsent()
  setCurrentWorkspace('acme')
})
afterEach(async () => {
  await unmount()
  // A test that failed with fake timers on has not restored them; the frame must come from the real clock.
  vi.useRealTimers()
  // Tiptap's deferred focus runs in a frame: let it run here, not in the next test.
  await new Promise((resolve) => requestAnimationFrame(resolve))
  vi.restoreAllMocks()
  history.pushState(null, '', '/')
})

describe('a comment that fails to send', () => {
  it('is back in the box, before what was typed since, and the toast says it is kept', async () => {
    let fail: (e: Error) => void = () => {}
    vi.spyOn(api, 'comment').mockReturnValue(new Promise((_, reject) => (fail = reject)))
    await mount(<CommentBox issueKey="ACM-1" />)
    await type('The first try')
    await send()
    expect(boxText()).toBe('')
    await type('and then more')
    await act(async () => fail(new TypeError('Failed to fetch')))
    expect(boxText()).toBe('The first try\n\nand then more')
    expect(lastToast()?.message).toBe('Could not send your comment. Your text is still here')
  })

  it('is there when the issue is opened again, and gone once it is sent', async () => {
    let fail: (e: Error) => void = () => {}
    const comment = vi.spyOn(api, 'comment').mockReturnValue(new Promise((_, reject) => (fail = reject)))
    await mount(<CommentBox issueKey="ACM-1" />)
    await type('Left behind')
    await send()
    await unmount()
    await act(async () => fail(new ApiError(503, 'unavailable', 'Down')))
    await mount(<CommentBox issueKey="ACM-1" />)
    expect(boxText()).toBe('Left behind')
    comment.mockResolvedValue({ events: [] } as never)
    await send()
    expect(boxText()).toBe('')
    await unmount()
    await mount(<CommentBox issueKey="ACM-1" />)
    expect(boxText()).toBe('')
  })
})

describe('a comment that ends in an empty list item', () => {
  const list = (...items: string[]) =>
    act(async () => void editor().commands.setContent({ type: 'bulletList', content: items.map((text) => ({ type: 'listItem', content: [{ type: 'paragraph', content: text ? [{ type: 'text', text }] : [] }] })) }, { emitUpdate: true }))
  const button = () => host.querySelector<HTMLButtonElement>('button[aria-label="Send"], button.send')!

  it('goes without it, and with nothing else in it there is nothing to send', async () => {
    const comment = vi.spyOn(api, 'comment').mockResolvedValue({ events: [] } as never)
    await mount(<CommentBox issueKey="ACM-1" />)
    await list('')
    expect(button().disabled).toBe(true)
    await list('one', 'two', '')
    expect(button().disabled).toBe(false)
    await send()
    expect(comment.mock.calls.map(([, body]) => body)).toEqual(['- one\n- two'])
  })
})

describe('a comment left half written', () => {
  const reply = { issueKey: 'ACM-1', id: 'c1', author: 'a1', text: 'Which day?' }
  const attach = () => act(async () => void host.querySelector<HTMLButtonElement>('button[aria-label="Attach file"]')!.click())
  const chips = () => [...host.querySelectorAll('.composer-chip .name')].map((c) => c.textContent)
  const writeWithFile = async () => {
    vi.spyOn(api, 'uploadFile').mockResolvedValue({ events: [added], file: plan })
    vi.mocked(pickFiles).mockResolvedValueOnce([new File(['plan'], plan.name)])
    await mount(<CommentBox issueKey="ACM-1" />)
    await type('Friday works')
    await attach()
  }
  /** As the composer does when its issue is left: the reply is not carried to the next. */
  const leave = async () => {
    await unmount()
    await act(async () => useReply.getState().cancel())
  }

  it('is kept as it is typed, and is back with its file and its reply', async () => {
    const remove = vi.spyOn(api, 'removeFile').mockResolvedValue(undefined)
    vi.spyOn(api, 'fileGone').mockResolvedValue(false)
    await writeWithFile()
    await act(async () => useReply.getState().reply(reply))
    expect(commentDraft('ACM-1').read()).toMatchObject({ body: 'Friday works', files: [{ file: { id: 'a_1' } }], reply: { id: 'c1' } })
    await leave()
    useUploads.setState({ held: {} })
    await mount(<CommentBox issueKey="ACM-1" />)
    expect(boxText()).toBe('Friday works')
    expect(chips()).toEqual(['plan.pdf'])
    expect(useReply.getState().target).toEqual(reply)
    expect(useUploads.getState().held).toEqual({ a_1: true })
    expect(remove).not.toHaveBeenCalled()
    await leave()
  })

  // As on a first load: by the time its effects run, the editor has given up on being shown and made way for another.
  it.each([
    ['its draft', () => commentDraft('ACM-1').write({ body: 'Friday works', files: [], reply: null }), 'Friday works'],
    ['a reply chosen before it was there', () => useReply.getState().reply(reply), ''],
  ])('comes up late with %s', async (_, before, text) => {
    const Late = () => {
      useLayoutEffect(() => void vi.advanceTimersByTime(10), [])
      return null
    }
    before()
    vi.useFakeTimers()
    await mount(
      <>
        <CommentBox issueKey="ACM-1" />
        <Late />
      </>,
    )
    vi.useRealTimers()
    expect(boxText()).toBe(text)
    await leave()
  })

  it('leaves nothing once it is emptied', async () => {
    await mount(<CommentBox issueKey="ACM-1" />)
    await type('Never mind')
    await act(async () => void editor().commands.clearContent(true))
    expect(commentDraft('ACM-1').read()).toBeUndefined()
  })

  it.each([
    ['says a file that is gone is gone, and keeps the text', true, [], 'plan.pdf is no longer on the server, so it was taken off. Your text is kept.'],
    ['keeps a file the server does not say is gone', false, ['plan.pdf'], undefined],
  ])('%s', async (_, gone, files, said) => {
    vi.spyOn(api, 'fileGone').mockResolvedValue(gone)
    await writeWithFile()
    await leave()
    await mount(<CommentBox issueKey="ACM-1" />)
    expect(boxText()).toBe('Friday works')
    expect(chips()).toEqual(files)
    expect(host.querySelector('.draft-gone')?.textContent).toBe(said)
    expect(commentDraft('ACM-1').read()?.files).toHaveLength(files.length)
  })
})

describe('a comment with a file and no text', () => {
  const attach = () => act(async () => void host.querySelector<HTMLButtonElement>('button[aria-label="Attach file"]')!.click())
  const chips = () => [...host.querySelectorAll('.composer-chip .name')].map((c) => c.textContent)
  const sendButton = () => host.querySelector<HTMLButtonElement>('button[aria-label="Send comment"]')!
  const commandEnter = () => act(async () => void host.querySelector('.ProseMirror')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', metaKey: true, bubbles: true, cancelable: true })))
  const attachFile = async () => {
    vi.spyOn(api, 'uploadFile').mockResolvedValue({ events: [added], file: plan })
    vi.mocked(pickFiles).mockResolvedValueOnce([new File(['plan'], plan.name)])
    await mount(<CommentBox issueKey="ACM-1" />)
    await attach()
  }

  it('is off until there is text, and ⌘↵ sends nothing meanwhile', async () => {
    const comment = vi.spyOn(api, 'comment').mockResolvedValue({ events: [] } as never)
    await attachFile()
    expect(sendButton().disabled).toBe(true)
    await commandEnter()
    expect(comment).not.toHaveBeenCalled()
    expect(chips()).toEqual(['plan.pdf'])
    await type('Friday works')
    expect(sendButton().disabled).toBe(false)
    await act(async () => void editor().commands.clearContent(true))
    expect(sendButton().disabled).toBe(true)
    expect(chips()).toEqual(['plan.pdf'])
  })

  it('comes back with its file, and Send is off until it is written', async () => {
    vi.spyOn(api, 'fileGone').mockResolvedValue(false)
    commentDraft('ACM-1').write({ body: '', files: [{ file: plan, inline: false }], reply: null })
    await mount(<CommentBox issueKey="ACM-1" />)
    expect(chips()).toEqual(['plan.pdf'])
    expect(sendButton().disabled).toBe(true)
  })

  it.each([
    ['spaces', () => type('   ')],
    ['blank lines', () => act(async () => void editor().commands.enter())],
  ])('is off with only %s written', async (_, write) => {
    const comment = vi.spyOn(api, 'comment').mockResolvedValue({ events: [] } as never)
    await attachFile()
    await write()
    expect(sendButton().disabled).toBe(true)
    await commandEnter()
    expect(comment).not.toHaveBeenCalled()
    expect(chips()).toEqual(['plan.pdf'])
  })

  it('sends with its file once there is text', async () => {
    const comment = vi.spyOn(api, 'comment').mockResolvedValue({ events: [] } as never)
    await attachFile()
    await type('Friday works')
    await act(async () => sendButton().click())
    expect(comment).toHaveBeenCalledWith('ACM-1', 'Friday works', ['a_1'], undefined, expect.any(String))
    expect(chips()).toEqual([])
  })
})

describe('a write that does not reach the server', () => {
  const offline = () => vi.spyOn(globalThis, 'fetch').mockRejectedValue(new TypeError('Failed to fetch'))
  /** Every message as it is put up, a renewed one again. */
  const toasts = () => {
    const said: string[] = []
    const seen = new Set<unknown>()
    const stop = useToast.subscribe((s) => {
      for (const t of s.toasts) if (!t.leaving && !seen.has(t)) (seen.add(t), said.push(t.message))
    })
    return { said, stop }
  }
  const up = () => useToast.getState().toasts.filter((t) => !t.leaving).map((t) => t.message)

  it('says once that the app is offline and the comment is kept', async () => {
    offline()
    await mount(<CommentBox issueKey="ACM-1" />)
    await type('Written offline')
    const { said, stop } = toasts()
    await send()
    stop()
    expect(said).toEqual(["Could not send your comment. You're offline. Your text is still here"])
  })

  it('says once that the app is offline and the answer is kept', async () => {
    offline()
    const r = useReplica.getState().view.requests['r1']!
    const { said, stop } = toasts()
    await act(async () => void sendAnswer(r, { values: { why: { type: 'free_text', text: 'Because' } } }, 'Lark', { quiet: true }))
    stop()
    expect(said).toEqual(["Could not send your answer. You're offline. It is still here"])
  })

  it('leaves an older Undo up and takes its own "Sent" away when the answer is lost', async () => {
    offline()
    showToast('ACM-2 deleted', 'trash-2', () => {})
    const r = useReplica.getState().view.requests['r1']!
    await act(async () => void sendAnswer(r, { words: 'Because' }, 'Lark'))
    expect(up()).toEqual(['ACM-2 deleted', "Could not send your answer. You're offline. It is still here"])
  })

  it.each([
    ['a new issue', () => createIssue({ project_id: 'p1', title: 'Written offline' }), 'Could not create the issue'],
    ['a new recurring issue', () => createRecurrence('p1', { title: 'Weekly', text: 'every week' }), 'Could not create the recurring issue'],
  ])('says once that the app is offline and %s is kept', async (_, create, what) => {
    offline()
    const { said, stop } = toasts()
    expect(await create()).toBeNull()
    stop()
    expect(said).toEqual([`${what}. You're offline. Your text is still here`])
  })

  it('still says why the server refused a new issue', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(new ApiError(400, 'validation', 'The title is too long'))
    await createIssue({ project_id: 'p1', title: 'Long' })
    expect(lastToast()?.message).toBe('The title is too long')
  })
})

describe('a failure heard after its workspace was left', () => {
  /** The server holds its answer until the test loses the line. */
  const held = () => {
    let lose: () => void = () => {}
    vi.spyOn(globalThis, 'fetch').mockReturnValue(new Promise((_, reject) => (lose = () => reject(new TypeError('Failed to fetch')))))
    return () => act(async () => lose())
  }
  const switchWorkspace = () => {
    setCurrentWorkspace('')
    setCurrentWorkspace('work')
  }

  it('still offers to open the comment where it was written', async () => {
    const lose = held()
    await mount(<CommentBox issueKey="ACM-1" />)
    await type('Written in acme')
    await send()
    await unmount()
    switchWorkspace()
    await lose()
    expect(lastToast()).toMatchObject({ actionLabel: 'Open', message: expect.stringContaining("You're offline. Your text is kept") })
  })

  it('takes the Undo with it on leaving, and not the way back', async () => {
    const lose = held()
    await mount(<CommentBox issueKey="ACM-1" />)
    await type('Written in acme')
    await send()
    await unmount()
    await lose()
    showToast('ACM-2 deleted', 'trash-2', () => {})
    await act(async () => dismissButtons())
    expect(useToast.getState().toasts.filter((t) => !t.leaving).map((t) => t.actionLabel)).toEqual(['Open'])
  })

  it('offers one way back for each thing: the same one again renews it', async () => {
    let lose: (e: Error) => void = () => {}
    vi.spyOn(api, 'comment').mockImplementation(() => new Promise((_, reject) => (lose = reject)))
    const writeAndLeave = async (issueKey: string) => {
      await mount(<CommentBox issueKey={issueKey} />)
      await type('Lost')
      await send()
      await unmount()
      await act(async () => lose(new TypeError('Failed to fetch')))
    }
    await writeAndLeave('ACM-1')
    await writeAndLeave('ACM-9')
    await writeAndLeave('ACM-1')
    expect(useToast.getState().toasts.map((t) => t.message.match(/ACM-\d/)![0])).toEqual(['ACM-1', 'ACM-9'])
    // Something on screen for the afterEach to take down.
    await mount(<CommentBox issueKey="ACM-1" />)
  })

  it('still offers the way back to the answer', async () => {
    const lose = held()
    const r = useReplica.getState().view.requests['r1']!
    history.pushState(null, '', '/acme/issue/ACM-1')
    await act(async () => void sendAnswer(r, { words: 'Because' }, 'Lark', { quiet: true }))
    switchWorkspace()
    history.pushState(null, '', '/work/decisions')
    await lose()
    expect(lastToast()?.actionLabel).toBe('Back to it')
  })
})

describe('a new issue that fails to send', () => {
  it('says so in words, and that the text is kept', async () => {
    vi.spyOn(api, 'createIssue').mockRejectedValue(new TypeError('Failed to fetch'))
    expect(await createIssue({ project_id: 'p1', title: 'Written offline' })).toBeNull()
    expect(lastToast()?.message).toBe('Could not create the issue. Your text is still here')
  })
})

describe('a comment put back in the box', () => {
  const failOnce = async () => {
    vi.spyOn(api, 'comment').mockRejectedValue(new TypeError('Failed to fetch'))
    await mount(
      <StrictMode>
        <CommentBox issueKey="ACM-1" />
      </StrictMode>,
    )
    await type('Only once')
    await send()
  }

  it('is there once, also when the box is mounted again', async () => {
    await failOnce()
    await unmount()
    await mount(
      <StrictMode>
        <CommentBox issueKey="ACM-1" />
      </StrictMode>,
    )
    expect(boxText()).toBe('Only once')
  })

  it('does not outlive a sign-out', async () => {
    await failOnce()
    await act(async () => forgetUnsent())
    await unmount()
    await mount(<CommentBox issueKey="ACM-1" />)
    expect(boxText()).toBe('')
  })
})

describe('a decision answer that fails to send', () => {
  let flow: Flow
  const Asking = () => {
    const r = useReplica((s) => s.view.requests['r1']!)
    flow = useFlow(r, (req, body) => void sendAnswer(req, body, 'Lark'), true)
    return null
  }
  const answer = async () => {
    await act(async () => flow.set('why', { type: 'free_text', text: 'Because of the launch' }))
    await act(async () => flow.send())
  }

  it('is still in the request', async () => {
    vi.spyOn(api, 'answer').mockRejectedValue(new TypeError('Failed to fetch'))
    await mount(<Asking />)
    await answer()
    expect(lastToast()?.message).toBe('Could not send your answer. It is still here')
    expect(flow.sent).toBeNull()
    await unmount()
    await mount(<Asking />)
    expect(flow.draft.values.why).toEqual({ type: 'free_text', text: 'Because of the launch' })
  })

  it('stops watching for typing once the server has taken it', async () => {
    const watching = new Set<unknown>()
    const [add, remove] = [document.addEventListener.bind(document), document.removeEventListener.bind(document)]
    vi.spyOn(document, 'addEventListener').mockImplementation((type, listener, options) => {
      if (type === 'input') watching.add(listener)
      add(type, listener, options)
    })
    vi.spyOn(document, 'removeEventListener').mockImplementation((type, listener, options) => {
      if (type === 'input') watching.delete(listener)
      remove(type, listener, options)
    })
    vi.spyOn(api, 'answer').mockResolvedValue({ events: [] })
    await mount(<Asking />)
    await answer()
    expect(watching.size).toBe(0)
  })
})

describe('an answer that fails while a dialog is open', () => {
  it.each(['dialog', 'alertdialog', 'menu'])('leaves the %s where it is and offers the way back', async (role) => {
    let fail: (e: Error) => void = () => {}
    vi.spyOn(api, 'answer').mockReturnValue(new Promise((_, reject) => (fail = reject)))
    const r = useReplica.getState().view.requests['r1']!
    history.pushState(null, '', '/acme/issue/ACM-1')
    await act(async () => void sendAnswer(r, { words: 'Because' }, 'Lark', { quiet: true }))
    history.pushState(null, '', '/acme/my')
    const layer = document.body.appendChild(document.createElement('div'))
    layer.setAttribute('role', role)
    await act(async () => fail(new TypeError('Failed to fetch')))
    layer.remove()
    expect(lastToast()?.actionLabel).toBe('Back to it')
  })
})

describe('a HEIC photo pasted into a comment that the server stored as it came', () => {
  it('is a file of the comment, not a picture missing from its text', async () => {
    const stored = { ...plan, name: 'IMG_0001.heic', type: 'application/octet-stream' }
    vi.spyOn(api, 'uploadFile').mockResolvedValue({ events: [{ ...added, payload: stored }], file: stored })
    await mount(<CommentBox issueKey="ACM-1" />)
    const files = [new File(['x'], stored.name, { type: 'image/heic' })]
    await act(async () => void editor().view.someProp('handlePaste', (paste) => paste(editor().view, { clipboardData: { files, getData: () => '' }, preventDefault: () => {} } as never, null as never)))
    expect([...host.querySelectorAll('.composer-chip .name')].map((c) => c.textContent)).toEqual([stored.name])
    expect(editor().getText()).toBe('')
  })
})

describe('one answer of several that fails to send', () => {
  const rs = () => ['r1', 'r2'].map((id) => useReplica.getState().view.requests[id]!)
  const Bundled = () => <BundleCard ids={['r1', 'r2']} me="u1" />
  const Listed = () => {
    useReplica((s) => s.view.requests)
    return <AgendaDetail g={{ kind: 'group', id: 'g1', issue_key: 'ACM-1', requests: rs() } as never} onAllSent={() => {}} onEdge={() => {}} />
  }
  const openField = () =>
    host.querySelector('[aria-expanded="true"]')!.parentElement!.querySelector<HTMLElement & { editor: import('@tiptap/core').Editor }>('.ProseMirror')!.editor

  it.each([
    ['the card on the issue', Bundled],
    ['the list of a group', Listed],
  ])('opens its line again in %s', async (_, Screen) => {
    let fail: (e: Error) => void = () => {}
    vi.spyOn(api, 'answer').mockReturnValue(new Promise((_, reject) => (fail = reject)))
    Element.prototype.scrollIntoView = () => {}
    await mount(<Screen />)
    await act(async () => void openField().chain().selectAll().insertContent('The first one').run())
    const sendButton = [...host.querySelectorAll<HTMLButtonElement>('[aria-expanded="true"] ~ * button.primary, button.primary')].find((b) => b.textContent!.startsWith('Send'))!
    await act(async () => sendButton.click())
    expect(openField().getText()).toBe('')
    await act(async () => fail(new TypeError('Failed to fetch')))
    expect(openField().getText()).toBe('The first one')
  })
})
