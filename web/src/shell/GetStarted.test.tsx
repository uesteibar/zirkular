// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import type { Member, Workspace } from '../api'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { filterItems, useMenu } from '../ui/menu'
import { useUi } from '../ui/state'
import { GetStarted } from './GetStarted'
import { useWorkspaces } from './workspaces'

const event = (seq: number, kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key, payload })
const me = event(1, 'member.joined', { id: 'u1', name: 'Ane', short: 'Ane', kind: 'human' })
const lark = event(2, 'member.joined', { id: 'a1', name: 'Lark', short: 'Lark', kind: 'agent', connected_by: 'u1' })
const web = event(3, 'project.created', { id: 'p1', key: 'WEB', name: 'Website' })
const draft = event(4, 'issue.created', { key: 'WEB-1', project_id: 'p1', title: 'Draft the About page', status: 'todo', assignee_id: 'a1' }, 'WEB-1')

let workspaces = 0
let root: Root
let host: HTMLElement

/** Each test is in its own workspace, so that nothing kept on the device leaks into the next one. */
const workspace = (): Workspace => ({ id: `w${++workspaces}`, slug: 'home', name: 'Home', role: 'member', owners: [] })

const seed = (events: LogEvent[], caughtUp = true) => {
  const base = applyEvents(EMPTY_REPLICA, events)
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready', caughtUp })
}
const mount = () =>
  act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(<GetStarted />)
  })
const unmount = () =>
  act(async () => {
    root.unmount()
    host.remove()
  })
const remount = async () => {
  await unmount()
  await mount()
}

const card = () => host.querySelector('.gs-card')
const steps = () => [...host.querySelectorAll<HTMLButtonElement>('.gs-step')]
/** Each step as it reads: whether it is ticked, and whether it is the one to do now. */
const states = () => steps().map((b) => (b.disabled ? 'done' : b.classList.contains('next') ? 'next' : 'open'))
const click = (name: string) => act(async () => void [...host.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent) === name)!.click())
const receive = (...events: LogEvent[]) => act(async () => receiveEvents(events))

beforeEach(async () => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  const home = workspace()
  useWorkspaces.setState({ list: [home], open: home.id })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUi.setState({ connect: false, newProject: false, newIssue: null, dailyDay: null })
  useMenu.setState({ menu: null, lastClosed: null })
  seed([me])
  await mount()
})
afterEach(unmount)

describe('the Get started card', () => {
  it('shows a new person the three steps, the first one to do now', () => {
    expect(steps().map((b) => b.textContent)).toEqual(['Connect an agent', 'Create a shared project', 'Give it an issue'])
    expect(states()).toEqual(['next', 'open', 'open'])
  })

  it('waits until the replica is caught up', async () => {
    seed([me], false)
    await remount()
    expect(card()).toBeNull()
  })

  it('ticks a step as it happens', async () => {
    await receive(lark)
    expect(states()).toEqual(['done', 'next', 'open'])
    expect(steps()[0].getAttribute('aria-label')).toBe('Connect an agent, done')
    // Only a step that was ticked while the card was up moves.
    expect(steps()[0].querySelector('i')!.className).toBe('gs-new')
    await remount()
    expect(steps()[0].querySelector('i')!.className).toBe('')
  })

  it('opens the connect sheet and the New project dialog', async () => {
    await click('Connect an agent')
    expect(useUi.getState().connect).toBe(true)
    await click('Create a shared project')
    expect(useUi.getState().newProject).toBe(true)
  })

  it('opens a new issue for my agent, in a project it can use', async () => {
    await receive(lark, web)
    await click('Give it an issue')
    expect(useUi.getState().newIssue).toMatchObject({ pick: { project: 'p1', assignee: 'a1' } })
  })

  it('opens a plain new issue while I have no agent', async () => {
    await click('Give it an issue')
    expect(useUi.getState().newIssue).not.toBeNull()
    expect(useUi.getState().newIssue!.pick).toBeUndefined()
  })

  it('stays hidden once hidden', async () => {
    await click('Hide')
    expect(card()).toBeNull()
    await remount()
    expect(card()).toBeNull()
  })

  it('is over for good once all three were done, whatever is undone later', async () => {
    await receive(lark, web, draft)
    expect(card()).toBeNull()
    await receive(event(5, 'member.revoked', { id: 'a1' }))
    expect(card()).toBeNull()
    await remount()
    expect(card()).toBeNull()
  })

  it('has the same steps behind the one button of the folded sidebar', async () => {
    await receive(lark)
    await click('Get started')
    const items = () => filterItems(useMenu.getState().menu!, '')
    expect(items().map((x) => [x.label, !!x.disabled])).toEqual([
      ['Connect an agent', true],
      ['Create a shared project', false],
      ['Give it an issue', false],
      ['Hide these steps', false],
    ])
    await act(async () => useMenu.getState().menu!.onPick(items()[1].id))
    expect(useUi.getState().newProject).toBe(true)
    await act(async () => useMenu.getState().menu!.onPick(items()[3].id))
    expect(card()).toBeNull()
  })
})
