// @vitest-environment jsdom
import type { Editor } from '@tiptap/core'
import { act, StrictMode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { menuSig, useMenu } from '../ui/menu'
import { useUi } from '../ui/state'
import { resetToasts, useToast } from '../ui/toast'
import { Epics } from '../views/Epics'
import { useViews } from '../views/saved/page'
import { forgetUnsent } from '../views/unsent'
import { NewEpicHost } from './EpicUi'
import { closeNewEpic, editEpicField, openNewEpic, stopEditingEpic } from './epics'
import { useGlobalKeys } from './keys'
import { goTo, NavigatorBridge } from './navigator'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const EPICS = '/home/project/p1/epics'
const REFUSAL = 'description must have at most 1000 characters'
const FORMATTED = 'The **new** editor, see [the plan](https://example.com/plan).\n\n* one\n* two'

const created = (description: string): LogEvent => ({
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'epic.created',
  issue_key: null,
  payload: { id: 'e1', project_id: 'p1', name: 'Editor', description },
})

const project: LogEvent = { ...created(''), seq: 0, kind: 'project.created', payload: { id: 'p1', key: 'OPS', name: 'Ops' } }

type View = HTMLElement & { editor: Editor }
let root: Root
let host: HTMLElement
let saved: string[]

const Page = () => (useGlobalKeys(), <Epics />)
const show = async () => {
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  await act(async () =>
    root.render(
      <StrictMode>
        <MemoryRouter initialEntries={[EPICS]}>
          <NavigatorBridge />
          <Routes>
            <Route path="/:workspace/project/:id/epics" element={<Page />} />
            <Route path="*" element={null} />
          </Routes>
          <NewEpicHost />
        </MemoryRouter>
      </StrictMode>,
    ),
  )
}
const open = async (description: string) => {
  const base = applyEvents(EMPTY_REPLICA, [project, created(description)])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready', live: true, caughtUp: true })
  await show()
}
const away = () => act(async () => (root.unmount(), host.remove()))
const go = (to: string) => act(async () => goTo(to))
const text = () => host.querySelector<HTMLElement>('.epic-desc')!
const field = () => document.querySelector<View>('.ProseMirror')
const frame = () => act(() => new Promise<void>((resolve) => requestAnimationFrame(() => resolve())))
const edit = async () => {
  await act(async () => editEpicField('e1', 'description'))
  await frame()
}
const type = (words: string) => act(async () => void field()!.editor.commands.insertContent(words))
const write = (words: string) => act(async () => void field()!.editor.chain().selectAll().insertContent(words).run())
const press = (key: string, held: KeyboardEventInit = {}) => act(async () => void field()!.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...held })))
const leave = () => act(async () => field()!.blur())
const toasts = () => useToast.getState().toasts.map((t) => t.message)

beforeEach(() => {
  saved = []
  resetToasts()
  useMenu.setState({ menu: null, lastClosed: null })
  forgetUnsent()
  useSession.setState({ member: { id: 'u1' } as Member })
  vi.spyOn(api, 'updateEpic').mockImplementation(async (id, { description: to }) => {
    const from = useReplica.getState().base.epics[id]!.description
    saved.push(to!)
    return { events: [{ ...created(''), seq: saved.length + 1, kind: 'epic.updated', payload: { id, description: { from, to } } }] } as never
  })
})
afterEach(async () => {
  await act(async () => (stopEditingEpic(), closeNewEpic()))
  if (host.isConnected) await away()
  document.body.innerHTML = ''
  vi.restoreAllMocks()
})

describe('the description of an epic on the Epics page', () => {
  it('reads formatted, and is written formatted in its place', async () => {
    await open(FORMATTED)
    const link = text().querySelector('a')!
    expect(link.href).toBe('https://example.com/plan')
    expect(link.target).toBe('_blank')
    expect(text().querySelector('strong')!.textContent).toBe('new')
    expect([...text().querySelectorAll('li')].map((li) => li.textContent)).toEqual(['one', 'two'])
    await edit()
    expect(field()!.querySelector('strong')!.textContent).toBe('new')
  })

  it('is not rewritten by opening and leaving it, whatever its marks', async () => {
    await open(FORMATTED + '\n* ')
    await edit()
    await leave()
    expect(field()).toBeNull()
    expect(saved).toEqual([])
  })

  it('is saved once on leaving and on ⌘↵, as Markdown', async () => {
    await open(FORMATTED)
    await edit()
    await type(' and three')
    await leave()
    expect(field()).toBeNull()
    await edit()
    await press('Enter')
    await type('four')
    await press('Enter', { metaKey: true })
    expect(field()).toBeNull()
    expect(saved).toEqual([`${FORMATTED} and three`, `${FORMATTED} and three\n* four`])
  })

  it('is saved when the page is left with the caret in it, and Escape or no change still writes nothing', async () => {
    await open('Old')
    await edit()
    await go('/home/members')
    await go(EPICS)
    expect(field()).toBeNull()
    await edit()
    await write('Dropped')
    await press('Escape')
    await go('/home/members')
    await go(EPICS)
    expect(saved).toEqual([])
    await edit()
    await write('New')
    await go('/home/members')
    expect(saved).toEqual(['New'])
    await go(EPICS)
    expect(text().textContent).toBe('New')
  })

  it('too long is kept when the page is left with the caret in it, but not once its epic is gone, as at a sign-out', async () => {
    const long = 'x'.repeat(1001)
    await open('Old')
    await edit()
    await write(long)
    await go('/home/members')
    expect([saved, toasts()]).toEqual([[], [REFUSAL]])
    await go(EPICS)
    await frame()
    expect(field()!.textContent).toBe(long)
    forgetUnsent()
    await act(async () => useReplica.setState({ base: EMPTY_REPLICA, view: EMPTY_REPLICA }))
    expect(field()).toBeNull()
    expect(Object.keys(localStorage).filter((k) => k.startsWith('zk-draft'))).toEqual([])
  })

  it('takes ⌘B for bold, or for nothing in code, and the project keeps its layout', async () => {
    await open('')
    const layouts = () => JSON.stringify([useUi.getState().layouts, useViews.getState()])
    const before = layouts()
    await edit()
    await press('b', { ctrlKey: true })
    await type('now')
    expect(field()!.querySelector('strong')!.textContent).toBe('now')
    await write('<pre><code>let a</code></pre>')
    await press('b', { ctrlKey: true })
    expect(field()!.querySelector('pre')!.textContent).toContain('let a')
    expect(layouts()).toBe(before)
  })

  it('goes back on Escape, and an emptied one is saved as nothing', async () => {
    await open('- a')
    await edit()
    await write('gone')
    await press('Escape')
    expect(field()).toBeNull()
    expect(text().textContent).toBe('a')
    expect(saved).toEqual([])
    await edit()
    await act(async () => void field()!.editor.commands.setTextSelection({ from: 3, to: 4 }))
    await act(async () => void field()!.editor.commands.deleteSelection())
    await leave()
    expect(saved).toEqual([''])
  })

  it('goes on being edited while the / menu has the press, and has no @ menu', async () => {
    await open('')
    await edit()
    await type('@')
    expect(menuSig()).toBeUndefined()
    await type(' /')
    expect(menuSig()).toBe('slash')
    await leave()
    expect(field()).not.toBeNull()
  })

  it('is saved when Tab leaves it with the / menu open', async () => {
    await open('')
    await edit()
    await type('see /foo')
    expect(menuSig()).toBe('slash')
    const next = host.appendChild(document.createElement('button'))
    await act(async () => (field()!.focus(), next.focus()))
    expect(saved).toEqual(['see /foo'])
    expect(field()).toBeNull()
  })

  it('too long is not sent, and what was typed is there after leaving the page, until Escape', async () => {
    await open('Short')
    await edit()
    // Characters, not UTF-16 units: this many fit.
    await write('😀'.repeat(1000))
    await leave()
    expect(saved).toEqual(['😀'.repeat(1000)])
    await edit()
    await type('x')
    await leave()
    expect(toasts()).toEqual([REFUSAL])
    expect(saved).toHaveLength(1)
    await away()
    await show()
    await frame()
    expect(field()!.textContent).toBe('😀'.repeat(1000) + 'x')
    await press('Escape')
    await edit()
    expect(field()!.textContent).toBe('😀'.repeat(1000))
  })
})

describe('the description of a new epic', () => {
  const start = async () => {
    await open('')
    await act(async () => openNewEpic({ projectId: 'p1', anchor: null }))
    await act(async () => {
      const input = document.querySelector<HTMLInputElement>('[aria-label="Name"]')!
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, 'Billing')
      input.dispatchEvent(new Event('input', { bubbles: true }))
    })
  }

  it('is written as Markdown: Enter is a paragraph, ⌘↵ creates, and the same text goes with the same key', async () => {
    const send = vi.spyOn(api, 'createEpic').mockRejectedValue(new TypeError('Failed to fetch'))
    await start()
    await type('<p><strong>Pay</strong> once</p>')
    await press('Enter')
    await type('then rest')
    expect(send).not.toHaveBeenCalled()
    await press('Enter', { ctrlKey: true })
    await press('Enter', { ctrlKey: true })
    await type('!')
    await press('Enter', { ctrlKey: true })
    expect(send.mock.calls.map((c) => c[1].description)).toEqual(['**Pay** once\n\nthen rest', '**Pay** once\n\nthen rest', '**Pay** once\n\nthen rest!'])
    const [first, again, changed] = send.mock.calls.map((c) => c[2])
    expect(again).toBe(first)
    expect(changed).not.toBe(first)
  })

  it('too long is not sent, and stays in the dialog', async () => {
    const send = vi.spyOn(api, 'createEpic')
    await start()
    await type('x'.repeat(1001))
    await press('Enter', { metaKey: true })
    expect(send).not.toHaveBeenCalled()
    expect(toasts()).toEqual([REFUSAL])
    expect(field()!.textContent).toBe('x'.repeat(1001))
  })
})
