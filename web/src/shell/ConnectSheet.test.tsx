// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type Member, type Workspace } from '../api'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { useSession } from '../session'
import { useUi } from '../ui/state'
import { ConnectSheet } from './ConnectSheet'
import { useWorkspaces } from './workspaces'

const event = (seq: number, kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key, payload })
const me = event(1, 'member.joined', { id: 'u1', name: 'Ane', short: 'Ane', kind: 'human' })
const lark = event(10, 'member.joined', { id: 'a1', name: 'Lark', short: 'Lark', kind: 'agent', connected_by: 'u1' })
const web = event(5, 'project.created', { id: 'p1', key: 'WEB', name: 'Website' })
const mine = event(4, 'project.created', { id: 'p2', key: 'ANE', name: 'Ane', owner_id: 'u1' })

const workspace = (id: string, name: string): Workspace => ({ id, slug: id, name, role: 'member', owners: [] })

let root: Root
let host: HTMLElement

const open = async (events: LogEvent[], caughtUp = true) => {
  const base = applyEvents(EMPTY_REPLICA, events)
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready', caughtUp })
  useUi.setState({ connect: true })
  await act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <MemoryRouter>
        <ConnectSheet />
      </MemoryRouter>,
    )
  })
}
const receive = (...events: LogEvent[]) => act(async () => receiveEvents(events))

const title = () => host.querySelector('.sheet-h h2')!.textContent
const heading = () => host.querySelector('.connected h3')?.textContent
const says = () => host.querySelector('.connected p')?.textContent
const buttons = () => [...host.querySelectorAll('.connected button, .connected a')].map((b) => b.textContent)
const click = (name: string) => act(async () => void [...host.querySelectorAll('button')].find((b) => b.textContent === name)!.click())

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  useWorkspaces.setState({ list: [workspace('w1', 'Home')], open: 'w1' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUi.setState({ newProject: false, newIssue: null, dailyDay: null })
  vi.spyOn(api, 'createConnectCode').mockResolvedValue({ code: 'ABCD-1234', expires_at: Date.now() + 600_000 } as never)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  vi.restoreAllMocks()
})

describe('the connect sheet after the agent joined', () => {
  it('offers a project to share when the agent can use none', async () => {
    await open([me, mine])
    await receive(lark)
    expect(heading()).toBe('Lark is connected')
    expect(says()).toBe('It does not see your personal project. Create one to share with it.')
    expect(buttons()).toEqual(['Done', 'New project'])
    await click('New project')
    expect(useUi.getState()).toMatchObject({ connect: false, newProject: true })
  })

  it('offers the first issue, for that agent, when a shared project takes it', async () => {
    await open([me, mine, web])
    await receive(lark)
    expect(says()).toBe('Give it an issue to start with.')
    expect(buttons()).toEqual(['Done', 'New issue'])
    await click('New issue')
    expect(useUi.getState().connect).toBe(false)
    expect(useUi.getState().newIssue).toMatchObject({ pick: { project: 'p1', assignee: 'a1' } })
  })

  it('stays as it was once every step is done', async () => {
    const other = event(6, 'member.joined', { id: 'a0', name: 'Finch', short: 'Finch', kind: 'agent', connected_by: 'u1' })
    const issue = event(7, 'issue.created', { key: 'WEB-1', project_id: 'p1', title: 'Draft', status: 'todo', assignee_id: 'a0' }, 'WEB-1')
    await open([me, web, other, issue])
    await receive(lark)
    expect(heading()).toBe('Lark is connected to Home')
    expect(buttons()).toEqual(['Open profile', 'Done'])
  })

  it('stays as it was over a new issue, whose draft waits under it', async () => {
    useUi.setState({ newIssue: {} })
    await open([me, web])
    await receive(lark)
    expect(buttons()).toEqual(['Open profile', 'Done'])
  })

  it('does not take for new an agent that was there before the replica caught up', async () => {
    await open([me], false)
    await receive(lark)
    await act(async () => useReplica.setState({ caughtUp: true }))
    expect(heading()).toBeUndefined()
  })
})

describe('the title of the connect sheet', () => {
  it('is plain in my only workspace', async () => {
    await open([me])
    expect(title()).toBe('Connect an agent')
  })

  it('names the workspace the agent joins when I am in more than one', async () => {
    useWorkspaces.setState({ list: [workspace('w1', 'Home'), workspace('w2', 'Lab')], open: 'w2' })
    await open([me])
    expect(title()).toBe('Connect an agent to Lab')
  })
})

describe('Escape', () => {
  it('closes the sheet and nothing under it', async () => {
    const under = vi.fn()
    window.addEventListener('keydown', under)
    await open([me])
    await act(async () => void document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })))
    window.removeEventListener('keydown', under)
    expect(useUi.getState().connect).toBe(false)
    expect(under).not.toHaveBeenCalled()
  })
})
