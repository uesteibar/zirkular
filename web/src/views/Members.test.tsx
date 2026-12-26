// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { useUi } from '../ui/state'
import { Members } from './Members'

const event = (seq: number, kind: string, payload: object): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key: null, payload })
const me = event(1, 'member.joined', { id: 'u1', name: 'Ane', short: 'Ane', kind: 'human' })
const lark = event(2, 'member.joined', { id: 'a1', name: 'Lark', short: 'Lark', kind: 'agent' })

let root: Root
let host: HTMLElement

beforeEach(async () => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  const base = applyEvents(EMPTY_REPLICA, [me])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUi.setState({ connect: false })
  await act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <MemoryRouter>
        <Members />
      </MemoryRouter>,
    )
  })
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
})

const none = () => host.querySelector('.m-none')

describe('the agents of a workspace that has none', () => {
  it('say so, with the way to connect one', async () => {
    expect(none()!.textContent).toContain('No agents yet')
    expect(none()!.textContent).toContain('An agent joins with a prompt you paste into it.')
    const connect = none()!.querySelector('button')!
    expect(connect.textContent).toBe('Connect an agent')
    await act(async () => void connect.click())
    expect(useUi.getState().connect).toBe(true)
  })

  it('make room for the first one', async () => {
    await act(async () => receiveEvents([lark]))
    expect(none()).toBeNull()
    expect(host.textContent).toContain('Lark')
  })
})
