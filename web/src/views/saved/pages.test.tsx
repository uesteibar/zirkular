// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../../api'
import { applyEvents } from '../../replica/reducer'
import { receiveEvents, useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type LogEvent, type View } from '../../replica/types'
import { useSession } from '../../session'
import { PersonalProjectRow } from '../../shell/personalProject'
import { DeleteEpicHost, NewEpicHost } from '../../shell/EpicUi'
import { NavigatorBridge } from '../../shell/navigator'
import { setCurrentWorkspace } from '../../shell/workspace'
import { installLayers } from '../../ui/layers'
import { MenuHost, useMenu } from '../../ui/menu'
import { useUi } from '../../ui/state'
import { resetToasts } from '../../ui/toast'
import { lastToast } from '../../ui/toast.testkit'
import { AllProjects } from '../AllProjects'
import { ArchivedAddress, Epics, OpenEpic } from '../Epics'
import { Project } from '../Project'
import { useViews } from './page'

const display: View['display'] = { layout: 'list', group: 'none', daily_group: 'status', done: false, canceled: false, sub_issues: true }
const view = (id: string, name: string, rank: string, more: Partial<View> = {}): View => ({
  id, project_id: 'p1', name, rank, display, filters: [{ field: 'label', op: 'is', values: ['bug'] }], maker_id: 'u1', created_at: 1, ...more,
})
let seq = 0
const event = (kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq: ++seq, at: seq, actor: 'u2', kind, issue_key, payload })
const issue = (n: number, title: string, more: object = {}) =>
  event('issue.created', { project_id: 'p1', number: n, epic_id: null, title, description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' + n, ...more }, `OPS-${n}`)

let host: HTMLElement
let root: Root
let at = ''
let uninstall: () => void

function Where() {
  at = useLocation().pathname
  // What runs outside a component reads the address there.
  window.history.replaceState(null, '', at)
  return null
}

const show = (address: string) =>
  act(async () => {
    root.render(
      <MemoryRouter initialEntries={[address]}>
        <NavigatorBridge />
        <Where />
        <main id="main">
          <Routes>
            <Route path="/:workspace/all" element={<AllProjects />} />
            <Route path="/:workspace/project/:id" element={<Project />} />
            <Route path="/:workspace/project/:id/view/:viewId" element={<Project />} />
            <Route path="/:workspace/project/:id/epics" element={<Epics />} />
            <Route path="/:workspace/project/:id/epic/:epicId" element={<OpenEpic />} />
            <Route path="/:workspace/project/:id/archived" element={<ArchivedAddress />} />
          </Routes>
        </main>
        <PersonalProjectRow project={useReplica.getState().view.projects.p1!} />
        <MenuHost />
        <NewEpicHost />
        <DeleteEpicHost />
      </MemoryRouter>,
    )
  })

const settle = () => act(async () => void (await new Promise((r) => setTimeout(r, 5))))
const all = <T extends HTMLElement = HTMLElement>(selector: string) => [...document.querySelectorAll<T>(selector)]
const named = (name: string, selector = 'button, a') => {
  const found = all(selector).find((el) => (el.getAttribute('aria-label') ?? el.textContent)!.trim() === name)
  if (!found) throw new Error(`no "${name}" in ${all(selector).map((el) => el.getAttribute('aria-label') ?? el.textContent).join(' | ')}`)
  return found
}
async function press(el: HTMLElement) {
  act(() => {
    el.focus()
    el.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true }))
    el.click()
  })
  await settle()
}
async function key(name: string, el: Element = document.activeElement!) {
  act(() => void el.dispatchEvent(new KeyboardEvent('keydown', { key: name, bubbles: true, cancelable: true })))
  await settle()
}
async function type(el: HTMLInputElement, text: string) {
  act(() => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, text)
    el.dispatchEvent(new Event('input', { bubbles: true }))
  })
  await settle()
}
const pills = () => all('.ptabs [role="tab"]').map((p) => p.textContent)
const openPill = () => all('.ptabs [aria-selected="true"]')[0]!
const chips = () => all('.vchip').map((c) => c.getAttribute('aria-label'))
const menu = () => useMenu.getState().menu
const pick = async (label: string) => {
  const item = menu()!.items.find((i) => i.label === label) ?? menu()!.itemsNow!('').find((i) => i.label === label)!
  act(() => menu()!.onPick(item.id))
  await settle()
}

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  window.matchMedia = (query: string) => ({ matches: query.includes('reduced-motion'), addEventListener() {}, removeEventListener() {} }) as unknown as MediaQueryList
  Element.prototype.scrollIntoView = () => {}
  setCurrentWorkspace('home')
  seq = 0
  localStorage.clear()
  useSession.setState({ member: { id: 'u1' } as Member })
  useUi.setState({ layouts: {}, dailyGroups: {}, doneOpen: {}, canceledOpen: {}, laneClosed: {}, groupBy: 'none', groupByAll: 'project', showSubIssues: true, newIssue: null })
  useViews.setState(useViews.getInitialState())
  useMenu.setState({ menu: null })
  resetToasts()
  vi.spyOn(api, 'occurrences').mockResolvedValue({ occurrences: [] })
  const base = applyEvents(EMPTY_REPLICA, [
    event('project.created', { id: 'p1', key: 'OPS', name: 'Ops' }),
    event('project.created', { id: 'p2', key: 'WEB', name: 'Site' }),
    event('epic.created', { id: 'e1', project_id: 'p1', name: 'Billing', description: 'Invoices' }),
    event('epic.created', { id: 'e2', project_id: 'p1', name: 'Old work', description: '' }),
    event('epic.updated', { id: 'e2', archived: { from: false, to: true } }),
    event('view.created', view('v1', 'Bugs', 'V')),
    event('view.created', view('v2', 'Mine', 'k', { filters: [{ field: 'assignee', op: 'is', values: ['me'] }] })),
    issue(1, 'Fix the total', { labels: ['bug'], epic_id: 'e1' }),
    issue(2, 'Write the guide', { assignee_id: 'u1' }),
    issue(3, 'Shipped long ago', { epic_id: 'e1', status: 'done' }),
    issue(4, 'Archived work', { epic_id: 'e2' }),
  ])
  useReplica.setState({ base, view: base, held: [], overlays: [], phase: 'ready', caughtUp: true })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  uninstall = installLayers()
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  uninstall()
  setCurrentWorkspace('')
  vi.restoreAllMocks()
})

describe('the pills', () => {
  it('open a view, with its filters and nothing else around it', async () => {
    await show('/home/project/p1')
    expect(pills()).toEqual(['All issues', 'Bugs', 'Mine'])
    await press(named('Bugs', '[role="tab"]'))
    expect(at).toBe('/home/project/p1/view/v1')
    expect(all('.content [data-key]').map((r) => r.dataset.key)).toEqual(['OPS-1'])
    expect(all('.vbar')).toEqual([])
    expect(all('.view-badge')).toEqual([])
  })

  it('move with the arrows, which open the one they reach', async () => {
    await show('/home/project/p1')
    openPill().focus()
    await key('ArrowRight')
    expect([at, document.activeElement!.textContent]).toEqual(['/home/project/p1/view/v1', 'Bugs'])
    await key('End')
    expect(at).toBe('/home/project/p1/view/v2')
    await key('ArrowRight')
    expect([at, document.activeElement!.textContent]).toEqual(['/home/project/p1', 'All issues'])
    expect(all('.ptabs [role="tab"]').filter((p) => p.tabIndex === 0)).toEqual([openPill()])
  })

  it('open the one in focus also when two arrows come before the page is drawn', async () => {
    await show('/home/project/p1/view/v1')
    openPill().focus()
    act(() => {
      for (const name of ['ArrowRight', 'ArrowLeft']) document.activeElement!.dispatchEvent(new KeyboardEvent('keydown', { key: name, bubbles: true, cancelable: true }))
    })
    await settle()
    expect([at, document.activeElement!.textContent]).toEqual(['/home/project/p1/view/v1', 'Bugs'])
  })

  it('open the menu of the open view, which offers only the ways it can move, and gives the focus back', async () => {
    await show('/home/project/p1/view/v1')
    await press(openPill())
    expect(menu()!.items.map((i) => i.label)).toEqual(['Edit view', 'Duplicate', 'Copy link', 'Move right', 'Delete view'])
    await key('Escape')
    expect(document.activeElement).toBe(openPill())
  })
})

describe('the bar', () => {
  it('shows a change to a view, and Reset takes it away', async () => {
    await show('/home/project/p1/view/v1')
    act(() => useViews.setState({ changes: { v1: { filters: [{ field: 'assignee', op: 'is_not', values: ['me'] }] } } }))
    expect(chips()).toEqual(['Assignee is not Me'])
    await press(named('Reset'))
    expect(all('.vbar')).toEqual([])
    expect(document.activeElement).toBe(openPill())
  })

  it('has what All issues can do with its filters, and leaves after Clear', async () => {
    await show('/home/project/p1/epic/e1')
    expect(at).toBe('/home/project/p1')
    expect(chips()).toEqual(['Epic is Billing'])
    expect(all('.vbar-acts button').map((b) => b.textContent)).toEqual(['Clear', 'Save view'])
    await press(named('Clear'))
    expect(all('.vbar')).toEqual([])
  })

  it('turns a chip around, and takes it out', async () => {
    await show('/home/project/p1/epic/e1')
    await press(all('.vchip .vo')[0]!)
    expect(chips()).toEqual(['Epic is not Billing'])
    await press(named('Remove filter Epic'))
    expect(all('.vbar')).toEqual([])
    expect(document.activeElement).toBe(openPill())
  })
})

describe('the form', () => {
  it('needs a name, sends the filters on screen, and opens the view it made', async () => {
    const sent = vi.spyOn(api, 'createView').mockImplementation(async (_p, body) => {
      const made = view('v3', body.name, 'z', { filters: body.filters })
      return { view: made, events: [event('view.created', made)] }
    })
    await show('/home/project/p1/epic/e1')
    await press(named('Save view'))
    const name = document.querySelector<HTMLInputElement>('.vform-name')!
    expect(document.activeElement).toBe(name)
    expect((named('Create view') as HTMLButtonElement).disabled).toBe(true)
    await type(name, 'Billing work')
    expect(pills()).toEqual(['All issues', 'Bugs', 'Mine', 'Billing work'])
    await press(named('Create view'))
    expect(sent.mock.calls[0]![1]).toMatchObject({ name: 'Billing work', filters: [{ field: 'epic', op: 'is', values: ['e1'] }] })
    expect(at).toBe('/home/project/p1/view/v3')
    expect(lastToast()!.message).toBe('View saved for everyone in Ops')
  })

  it('gives everything back on Escape, and the focus to what opened it', async () => {
    await show('/home/project/p1/view/v1')
    await press(named('New view'))
    await key('Escape')
    expect(useViews.getState().form).toBeNull()
    expect(document.activeElement).toBe(named('New view'))
  })

  it('closes when the page behind it is left', async () => {
    await show('/home/project/p1/view/v1')
    await press(named('New view'))
    await press(named('All issues', '[role="tab"]'))
    expect([at, useViews.getState().form]).toEqual(['/home/project/p1', null])
  })
})

describe('the sidebar', () => {
  it.each(['/home/project/p1', '/home/project/p1/view/v1', '/home/project/p1/epics'])('marks the project at %s', async (address) => {
    await show(address)
    expect(all('.nav-item.on').map((a) => a.textContent!.trim())).toEqual(['Ops'])
  })
})

describe('a view that is gone', () => {
  it('waits while the app catches up, then says so and shows All issues', async () => {
    useReplica.setState({ caughtUp: false })
    await show('/home/project/p1/view/v9')
    expect([at, lastToast()]).toEqual(['/home/project/p1/view/v9', null])
    act(() => useReplica.setState({ caughtUp: true }))
    await settle()
    expect([at, lastToast()!.message]).toEqual(['/home/project/p1', 'This view was deleted'])
  })

  it('says so when someone else deletes the open one', async () => {
    await show('/home/project/p1/view/v1')
    act(() => receiveEvents([event('view.deleted', view('v1', 'Bugs', 'V'))]))
    await settle()
    expect([at, lastToast()!.message]).toEqual(['/home/project/p1', 'This view was deleted'])
  })

  it('comes back with Undo after a delete here, and opens again', async () => {
    vi.spyOn(api, 'deleteView').mockImplementation(async () => ({ events: [event('view.deleted', view('v1', 'Bugs', 'V'))] }) as never)
    vi.spyOn(api, 'restoreView').mockImplementation(async () => ({ events: [event('view.restored', view('v1', 'Bugs', 'V'))] }) as never)
    await show('/home/project/p1/view/v1')
    await press(openPill())
    await pick('Delete view')
    expect([at, pills(), lastToast()!.message]).toEqual(['/home/project/p1', ['All issues', 'Mine'], 'View deleted. Its issues stay'])
    await act(async () => lastToast()!.undo!())
    await settle()
    expect([at, pills()]).toEqual(['/home/project/p1/view/v1', ['All issues', 'Bugs', 'Mine']])
  })

  it('is back in its place when the server refuses the delete', async () => {
    vi.spyOn(api, 'deleteView').mockRejectedValue(new ApiError(403, 'forbidden', 'No'))
    await show('/home/project/p1/view/v1')
    await press(openPill())
    await pick('Delete view')
    expect(pills()).toEqual(['All issues', 'Bugs', 'Mine'])
  })
})

describe('the old addresses of epics', () => {
  it('leads an archived epic to its issues, in place of the filters there were', async () => {
    useViews.setState({ filters: { p1: [{ field: 'label', op: 'is', values: ['bug'] }] } })
    await show('/home/project/p1/epic/e2')
    expect(at).toBe('/home/project/p1')
    expect(all('.content [data-key]').map((r) => r.dataset.key)).toEqual(['OPS-4'])
  })

  it('says an unknown one is not found only once the app has caught up', async () => {
    useReplica.setState({ caughtUp: false })
    await show('/home/project/p1/epic/e9')
    expect(document.getElementById('main')!.textContent).toBe('')
    act(() => useReplica.setState({ caughtUp: true }))
    expect(document.getElementById('main')!.textContent).not.toBe('')
  })

  it('leads the archived list to the Epics page', async () => {
    await show('/home/project/p1/archived')
    expect(at).toBe('/home/project/p1/epics')
  })
})

describe('the Epics page', () => {
  it('lists the live ones with how far they are, and the archived ones with their issues', async () => {
    await show('/home/project/p1/epics')
    expect(all('.epic-row').map((r) => r.querySelector('.epic-open')!.textContent)).toEqual(['Billing'])
    expect(all('.epic-prog')[0]!.textContent).toBe('1 of 2 done')
    expect(all('.archived-row').map((r) => [r.querySelector('.m-name')!.textContent, r.querySelector('.m-stat')!.textContent])).toEqual([['Old work', '1 issue']])
  })

  it('renames in place from the menu', async () => {
    await show('/home/project/p1/epics')
    await press(named('Billing menu'))
    await pick('Rename')
    expect((document.activeElement as HTMLInputElement).value).toBe('Billing')
  })
})

describe('groups in the list', () => {
  beforeEach(async () => {
    act(() => receiveEvents([event('view.created', view('v3', 'By epic', 'z', { filters: [], display: { ...display, group: 'epic' } }))]))
    await show('/home/project/p1/view/v3')
  })

  it('say how far the whole epic is, whatever the list hides', () => {
    expect(all('.lane-h .epic-prog').map((p) => p.textContent)).toContain('1 of 2 done')
  })

  it('start an issue in their epic', async () => {
    await press(all('.lrows[data-lane="e1"]')[0]!.closest('.lgroup')!.querySelector<HTMLElement>('.group-add')!)
    expect(useUi.getState().newIssue).toMatchObject({ lane: { epic_id: 'e1' } })
  })

  it('leave what this device groups by alone', () => expect(useUi.getState().groupBy).toBe('none'))
})

describe('the Done group of a view', () => {
  const showView = async (filters: View['filters']) => {
    act(() => receiveEvents([event('view.created', view('v4', 'Finished', 'z', { filters }))]))
    await show('/home/project/p1/view/v4')
  }
  const doneRows = () => all('.lrows[data-status="done"] [data-key]').map((r) => r.dataset.key)
  const doneHeader = () => document.querySelector<HTMLElement>('[data-status="done"] button.group-fold')

  it('is open while a filter asks for it by name, whatever the switch says, and does not fold', async () => {
    await showView([{ field: 'status', op: 'is', values: ['done'] }])
    expect([doneRows(), doneHeader()]).toEqual([['OPS-3'], null])
  })

  it('folds for you alone: the view is not changed', async () => {
    await showView([])
    expect(doneRows()).toEqual([])
    await press(doneHeader()!)
    expect([doneRows(), all('.vbar')]).toEqual([['OPS-3'], []])
  })
})

describe('All projects', () => {
  it('filters the same way, with nothing to save and no epic to pick', async () => {
    await show('/home/all')
    await press(named('Filter'))
    expect(menu()!.itemsNow!('').map((i) => i.label)).not.toContain('Epic')
    act(() => useViews.setState({ filters: { all: [{ field: 'label', op: 'is', values: ['bug'] }] } }))
    expect(all('.content [data-key]').map((r) => r.dataset.key)).toEqual(['OPS-1'])
    expect(all('.vbar-acts button').map((b) => b.textContent)).toEqual(['Clear'])
  })
})
