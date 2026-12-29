// @vitest-environment jsdom
import type { Editor } from '@tiptap/core'
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../../api'
import { applyEvents } from '../../replica/reducer'
import { useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type AgentRequest, type AnswerDraft, type LogEvent } from '../../replica/types'
import { useSession } from '../../session'
import { setCurrentWorkspace } from '../../shell/workspace'
import { menuSig } from '../../ui/menu'
import { resetToasts } from '../../ui/toast'
import { answerSummary } from '../requestGroups'
import { AnswerText } from '../requests'
import { Decisions } from '../Decisions'
import { AgendaDetail } from '../inboxGroup/Agenda'
import { forgetUnsent } from '../unsent'
import { AnswerField } from './answerField'
import { AnsweredView } from './answered'
import { DecisionBody } from './Detail'
import { forgetDrafts, summarize } from './draft'

const issue: LogEvent = {
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ACM-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
}
const asking = (seq: number, id: string, blocks: unknown[]): LogEvent => ({
  seq,
  at: 2_000,
  actor: 'a1',
  kind: 'request.created',
  issue_key: 'ACM-1',
  payload: { id, to: 'u1', title: `Question ${id}`, blocks },
})
const another = (seq: number, key: string): LogEvent => ({ ...issue, seq, issue_key: key, payload: { ...(issue.payload as object), number: seq, title: key } })
const DRAFT = 'Hi *team*, the **launch** is on #12.\n- not a list to the editor'
const events = [
  issue,
  asking(2, 'text', [{ type: 'free_text', id: 'why' }]),
  asking(3, 'pick', [{ type: 'choice', id: 'db', options: [{ id: 'pg', label: 'Postgres' }, { id: 'sq', label: 'SQLite' }] }]),
  asking(4, 'draft', [{ type: 'draft', id: 'mail', text: DRAFT }]),
  another(5, 'ACM-2'),
  { ...asking(6, 'solo', [{ type: 'free_text', id: 'why' }]), issue_key: 'ACM-2' },
  another(7, 'ACM-3'),
  { ...asking(8, 'other', [{ type: 'free_text', id: 'why' }]), issue_key: 'ACM-3' },
  asking(9, 'look', [{ type: 'image', attachment: 'a_1', caption: 'One' }, { type: 'image', attachment: 'a_2', caption: 'Two' }, { type: 'choice', id: 'db', options: [{ id: 'pg', label: 'Postgres' }] }]),
]

// jsdom has no `isContentEditable`, which the request's keys read to leave a field's typing alone.
if (!('isContentEditable' in HTMLElement.prototype))
  Object.defineProperty(HTMLElement.prototype, 'isContentEditable', {
    get(this: HTMLElement) {
      return !!this.closest('[contenteditable="true"]')
    },
  })

let root: Root
let host: HTMLElement
let sent: AnswerDraft[]

const request = (id: string) => useReplica.getState().view.requests[id]!
const show = (node: React.ReactNode, at = '/') =>
  act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(<MemoryRouter initialEntries={[at]}>{node}</MemoryRouter>)
  })
const mount = (id: string) => show(<DecisionBody r={request(id)} phone={false} remember />)

type View = HTMLElement & { editor: Editor }
const field = () => host.querySelector<View>('.ProseMirror')!
const editor = () => field().editor
/** A key as the keyboard sends it, from where the focus is: it reaches the request's keys on the window too. */
const press = (key: string, held: KeyboardEventInit = {}) =>
  act(async () => void (document.activeElement ?? document.body).dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...held })))
/** As a person types: one character at a time, through the editor's input rules, and Enter as the key. */
const type = (text: string) =>
  act(async () => {
    for (const char of text) {
      if (char === '\n') {
        field().dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }))
        continue
      }
      const ed = editor()
      const { from, to } = ed.state.selection
      const plain = () => ed.state.tr.insertText(char, from, to)
      if (!ed.view.someProp('handleTextInput', (handle) => handle(ed.view, from, to, char, plain))) ed.view.dispatch(plain())
    }
  })
const paste = (text: string) =>
  act(async () => {
    const clipboardData = { getData: (kind: string) => (kind === 'text/plain' ? text : ''), files: [] }
    field().dispatchEvent(Object.assign(new Event('paste', { bubbles: true, cancelable: true }), { clipboardData }))
  })
/** Two frames: the one W waits for, and the one the editor's focus waits for. */
const frames = async () => {
  for (const _ of [1, 2]) await act(() => new Promise<void>((resolve) => requestAnimationFrame(() => resolve())))
}
const focusEditor = async () => {
  await act(async () => void editor().commands.focus('end'))
  await frames()
}

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  const base = applyEvents(EMPTY_REPLICA, events)
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready', live: true, caughtUp: true })
  useSession.setState({ member: { id: 'u1' } as Member })
  setCurrentWorkspace('acme')
  resetToasts()
  forgetUnsent()
  forgetDrafts()
  sent = []
  Element.prototype.scrollIntoView = () => {}
  vi.spyOn(api, 'answer').mockImplementation(async (_id, body) => (sent.push(body), { events: [] }))
})
afterEach(async () => {
  if (host?.isConnected) await act(async () => (root.unmount(), host.remove()))
  await new Promise((resolve) => requestAnimationFrame(resolve))
  vi.restoreAllMocks()
})

describe('an answer written in the editor', () => {
  it('reaches the agent as typed: no escapes, no lines joined, and ⌘↵ sends it once', async () => {
    await mount('text')
    await focusEditor()
    await type('a_b * c and 1.5 < 2, see #12 and [x]\nthe file is /srv/a_b/c_d.txt')
    await press('Enter', { shiftKey: true })
    await type('    indented')
    await paste('pasted line one\npasted *line* two')
    await type('\n    a paragraph that starts indented')
    await press('Enter', { metaKey: true })
    expect(sent).toEqual([
      {
        values: {
          why: {
            type: 'free_text',
            text: 'a_b * c and 1.5 < 2, see #12 and [x]\n\nthe file is /srv/a_b/c_d.txt\n    indentedpasted line one\npasted *line* two\n\n    a paragraph that starts indented',
          },
        },
      },
    ])
    // ⌘↵ in the editor breaks no line of its own.
    expect(editor().getJSON().content!.length).toBe(3)
  })

  it('shows formatting while it is written, and goes as Markdown', async () => {
    await mount('text')
    await focusEditor()
    await type('Use **Postgres** for *now*\n- one\ntwo\n\n`ok`')
    expect(field().querySelector('strong')?.textContent).toBe('Postgres')
    expect(field().querySelector('em')?.textContent).toBe('now')
    expect(field().querySelectorAll('li')).toHaveLength(2)
    expect(field().querySelector('code')?.textContent).toBe('ok')
    await press('Enter', { metaKey: true })
    expect(sent[0]).toEqual({ values: { why: { type: 'free_text', text: 'Use **Postgres** for *now*\n\n- one\n- two\n\n`ok`' } } })
  })

  it('is sent without the empty item the caret is left on', async () => {
    await mount('text')
    await focusEditor()
    await type('- one\ntwo\n')
    await press('Enter', { metaKey: true })
    expect(sent).toEqual([{ values: { why: { type: 'free_text', text: '- one\n- two' } } }])
  })

  it('opens no menu on @, and takes no request key while it has the caret', async () => {
    await mount('pick')
    await act(async () => void document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'w', bubbles: true })))
    await frames()
    expect(document.activeElement).toBe(field())
    await type('@ane')
    expect(menuSig()).toBeUndefined()
    await press('1')
    await press('w')
    expect(host.querySelector('[role="radio"][aria-checked="true"]')).toBeNull()
    await press('Escape')
    expect(document.activeElement).not.toBe(field())
  })

  it('is nothing once it is emptied, so the choices stay the answer', async () => {
    await mount('pick')
    await act(async () => void host.querySelector<HTMLButtonElement>('.rq-words-open')!.click())
    await focusEditor()
    await type('- x')
    await act(async () => void editor().commands.deleteRange({ from: editor().state.selection.from - 1, to: editor().state.selection.from }))
    expect(field().querySelector('li')).not.toBeNull()
    expect(host.querySelector('.rq-words-hint')!.textContent).toBe('Instead of the choices above, if none fits.')
    await act(async () => void host.querySelector<HTMLButtonElement>('[role="radio"]')!.click())
    expect(sent).toEqual([{ values: { db: { type: 'choice', option: 'pg', label: 'Postgres' } } }])
  })

  it('has the tools of a table while the caret is in a cell', async () => {
    await mount('text')
    await focusEditor()
    await paste('| Plan | Price |\n| --- | --- |\n| Pro | 10 |')
    const tool = (name: string) => [...document.querySelectorAll<HTMLButtonElement>('[role="toolbar"][aria-label="Table"] button')].find((b) => b.textContent === name)
    await act(async () => void editor().commands.setTextSelection(3))
    await act(async () => tool('Column right')!.click())
    await act(async () => tool('Delete column')!.click())
    await act(async () => tool('Row below')!.click())
    await press('Enter', { metaKey: true })
    expect(sent[0]).toEqual({ values: { why: { type: 'free_text', text: '| Plan | Price |\n| --- | --- |\n|  |  |\n| Pro | 10 |' } } })
  })

  it('comes back formatted when it did not go', async () => {
    vi.mocked(api.answer).mockRejectedValue(new TypeError('Failed to fetch'))
    await mount('pick')
    await act(async () => void host.querySelector<HTMLButtonElement>('.rq-words-open')!.click())
    await focusEditor()
    await type('**Neither**, use DuckDB')
    await press('Enter', { metaKey: true })
    await act(async () => {})
    expect(field().querySelector('strong')?.textContent).toBe('Neither')
    expect(editor().getText()).toBe('Neither, use DuckDB')
  })

  it('takes a value from elsewhere as a new start: ⌘Z neither undoes it nor brings back the old text', async () => {
    const changes: string[] = []
    const answer = (value: string) => <AnswerField pictures={{ upload: async () => null, append: () => {} }} value={value} onChange={(m) => changes.push(m)} label="Your answer" placeholder="Your answer…" />
    await show(answer(''))
    await focusEditor()
    await type('Old **text**')
    expect(changes.at(-1)).toBe('Old **text**')
    await act(async () => root.render(<MemoryRouter>{answer('From **elsewhere**, in full')}</MemoryRouter>))
    expect(field().querySelector('strong')?.textContent).toBe('elsewhere')
    changes.length = 0
    await focusEditor()
    await press('z', { ctrlKey: true })
    expect(editor().getText()).toBe('From elsewhere, in full')
    expect(changes).toEqual([])
    await type('\nand now')
    expect(changes.at(-1)).toBe('From **elsewhere**, in full\n\nand now')
  })

  it('is the note of a draft, while the draft stays its own text and goes as written', async () => {
    await mount('draft')
    expect(host.querySelector<HTMLTextAreaElement>('textarea.rq-doc-text')!.value).toBe(DRAFT)
    await act(async () => void host.querySelector<HTMLButtonElement>('.rq-words-open')!.click())
    await focusEditor()
    await type('Send it *today*')
    await press('Enter', { metaKey: true })
    expect(sent).toEqual([{ values: { mail: { type: 'draft', approved: true, text: DRAFT, changed: false, note: 'Send it *today*' } } }])
  })
})

describe('the keys of the page around the editor', () => {
  /** Keys a person types into the answer, as the keyboard sends them: from the editor, up to the window. */
  const typeKeys = async (keys: string) => {
    for (const key of keys) await press(key)
  }

  it('leave the request alone in the inbox: J and K are letters there', async () => {
    await show(
      <Routes>
        <Route path="/decisions/:id?" element={<Decisions />} />
      </Routes>,
      '/decisions/solo',
    )
    const title = () => host.querySelector('.ib-detail')?.textContent?.match(/Question \w+/)?.[0]
    const before = title()
    await focusEditor()
    await typeKeys('jkjk')
    expect(title()).toBe(before)
    expect(document.activeElement).toBe(field())
  })

  describe('with the viewer of what is asked about', () => {
    const viewer = () => document.querySelector<HTMLElement>('.rq-viewer')
    const docked = () => viewer()!.querySelector<View>('.ProseMirror')!
    const openDock = async () => {
      await mount('look')
      await press('w')
      await frames()
      await press('Escape')
      await press('f')
      await press('w')
      await frames()
    }

    it('are its own in the answer beside the picture: arrows move the caret and Escape leaves the field', async () => {
      await openDock()
      expect(document.activeElement).toBe(docked())
      const label = viewer()!.getAttribute('aria-label')
      await press('ArrowRight')
      expect(viewer()!.getAttribute('aria-label')).toBe(label)
      await press('Escape')
      expect(viewer()).not.toBeNull()
      expect(document.activeElement).not.toBe(docked())
    })

    it('W goes to the field of the page again once the viewer is closed', async () => {
      await openDock()
      await press('Escape')
      await press('Escape')
      expect(viewer()).toBeNull()
      await press('w')
      await frames()
      expect(document.activeElement).toBe(field())
    })
  })

  it('leave the line alone in a group: J and 1 are letters there, and Enter breaks the line', async () => {
    const rs = ['text', 'pick', 'draft'].map(request)
    await show(<AgendaDetail g={{ kind: 'group', id: 'g1', issue_key: 'ACM-1', requests: rs } as never} onAllSent={() => {}} onEdge={() => {}} />)
    const open = () => host.querySelector('[aria-expanded="true"]')?.textContent
    const before = open()
    await focusEditor()
    await typeKeys('j1')
    await press('Enter')
    expect(open()).toBe(before)
    expect(document.activeElement).toBe(field())
    expect(editor().getJSON().content).toHaveLength(2)
    expect(sent).toEqual([])
  })
})

describe('an answer that was sent', () => {
  const answered = (id: string, answer: AnswerDraft): AgentRequest => ({ ...request(id), state: 'answered', answer: { ...answer, by: 'u1', at: 3_000 } })
  const markup = async (node: React.ReactNode) => {
    await show(node)
    const html = host.innerHTML
    await act(async () => (root.unmount(), host.remove()))
    return html
  }

  it('reads formatted in full, and in plain words where it is a line', async () => {
    const r = answered('pick', { words: '**Neither**: use `duck_db`\n\n- one\n- two' })
    const full = await markup(<AnsweredView r={r} a={r.answer!} />)
    expect(full).toContain('<strong>Neither</strong>')
    expect(full).toContain('<code>duck_db</code>')
    expect(full).toMatch(/<li>one<\/li>/)
    expect(await markup(<AnswerText r={r} />)).toContain('<strong>Neither</strong>')
    expect(summarize(r, r.answer!)).toBe('Neither: use duck_db\none\ntwo')
    expect(answerSummary(r)).toBe('Neither: use duck_db')
  })

  it('is the words of its table or its code where it is a line', () => {
    const table = answered('text', { values: { why: { type: 'free_text', text: '| Plan | Price |\n| --- | --- |\n| Pro | 10 |' } } })
    expect(answerSummary(table)).toBe('Plan Price Pro 10')
    const code = answered('pick', { words: '```\n# install first\nnpm ci\n```' })
    expect(answerSummary(code)).toBe('# install first npm ci')
  })

  it('keeps the line breaks of an answer written before it was Markdown', async () => {
    const r = answered('text', { values: { why: { type: 'free_text', text: 'First line\nsecond line, a_b * c' } } })
    expect(await markup(<AnsweredView r={r} a={r.answer!} />)).toContain('First line<br>second line, a_b * c')
    expect(await markup(<AnswerText r={r} />)).toContain('First line<br>second line, a_b * c')
  })

  it('reads the note of an approval formatted', async () => {
    const r = answered('draft', { values: { mail: { type: 'draft', approved: true, text: DRAFT, changed: false, note: 'Send it *today*' } } })
    expect(await markup(<AnsweredView r={r} a={r.answer!} />)).toContain('Send it <em>today</em>')
    expect(await markup(<AnswerText r={r} />)).toContain('Send it <em>today</em>')
  })

  describe('says what was decided for each block', () => {
    const full = async (block: unknown, value: unknown) => {
      const r = { ...answered('pick', { values: { b: value } as AnswerDraft['values'] }), blocks: [block] } as AgentRequest
      const page = document.createElement('div')
      page.innerHTML = await markup(<AnsweredView r={r} a={r.answer!} />)
      return page.querySelector('.rq-ans-block')!
    }

    it('a draft: as written, with its changes, or rejected', async () => {
      const draft = { type: 'draft', id: 'b', text: 'one two' }
      expect((await full(draft, { type: 'draft', approved: true })).textContent).toBe('Approved as written')
      const changed = await full(draft, { type: 'draft', approved: true, text: 'one three', note: 'Now' })
      expect(changed.textContent).toContain('Approved with 1 change')
      expect(changed.querySelector('.rq-doc ins')).not.toBeNull()
      expect(changed.textContent).toContain('Now')
      const rejected = await full(draft, { type: 'draft', approved: false, text: 'one three' })
      expect(rejected.textContent!.trim()).toBe('Rejected')
    })

    it('an approval: either way, with its note', async () => {
      const approval = { type: 'approval', id: 'b' }
      expect((await full(approval, { type: 'approval', approved: true })).textContent).toBe('Approved')
      expect((await full(approval, { type: 'approval', approved: false, note: 'Not yet' })).textContent!.trim()).toBe('RejectedNot yet')
    })

    it('a design: its name and its picture, or the name kept with the answer when the design is gone', async () => {
      const variants = { type: 'variants', id: 'b', options: [{ id: '1', label: 'Dense', image: 'a_1' }, { id: '2', label: 'Airy', demo: 'a_2' }] }
      const pictured = await full(variants, { type: 'variants', option: '1', label: 'Dense' })
      expect(pictured.textContent).toBe('Dense')
      expect(pictured.querySelector('.rq-ans-pic')).not.toBeNull()
      const demo = await full(variants, { type: 'variants', option: '2', label: 'Airy' })
      expect(demo.textContent).toBe('Airy')
      expect(demo.querySelector('.rq-ans-pic')).toBeNull()
      expect((await full(variants, { type: 'variants', option: '9', label: 'Gone' })).textContent).toBe('Gone')
    })

    it('words and choices: after the label of the block, when it has one', async () => {
      const options = [{ id: 'pg', label: 'Postgres' }]
      expect((await full({ type: 'choice', id: 'b', label: 'Engine', options }, { type: 'choice', option: 'pg', label: 'Postgres' })).textContent).toBe('EnginePostgres')
      expect((await full({ type: 'choice', id: 'b', options }, { type: 'choice', option: 'pg', label: 'Postgres' })).textContent).toBe('Postgres')
      expect((await full({ type: 'free_text', id: 'b', label: 'Why' }, { type: 'free_text', text: 'It is *small*' })).textContent).toBe('WhyIt is small')
      expect((await full({ type: 'free_text', id: 'b' }, { type: 'free_text', text: 'Small' })).textContent).toBe('Small')
    })
  })

  it('reads formatted in full when it was recorded from elsewhere, and says where it came from', async () => {
    const elsewhere = (id: string, answer: AnswerDraft) => ({ ...answered(id, answer), answer: { ...answered(id, answer).answer!, via: 'elsewhere' as const, where: 'Said in *chat*' } })
    const words = await markup(<AnswerText r={elsewhere('pick', { words: '**Neither**:\n\n- one\n- two' })} />)
    expect(words).toContain('recorded')
    expect(words).toContain('<strong>Neither</strong>')
    expect(words).toMatch(/<li>one<\/li>/)
    expect(words).toContain('Said in *chat*')
    expect(await markup(<AnswerText r={elsewhere('text', { values: { why: { type: 'free_text', text: 'Use *SQLite*' } } })} />)).toContain('Use <em>SQLite</em>')
    const note = await markup(<AnswerText r={elsewhere('draft', { values: { mail: { type: 'draft', approved: true, text: DRAFT, changed: false, note: 'Send it *today*' } } })} />)
    expect(note).toContain('Send it <em>today</em>')
    expect(note).toContain('Said in *chat*')
  })
})
