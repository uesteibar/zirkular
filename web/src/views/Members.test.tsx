// @vitest-environment jsdom
import { act, type ReactNode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { receiveEvents, useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent, type Member } from '../replica/types'
import { useSession } from '../session'
import { ROUTE } from '../shell/routes'
import { useUi } from '../ui/state'
import { Member as Profile, Members } from './Members'

const event = (seq: number, kind: string, payload: object): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key: null, payload })
const me = event(1, 'member.joined', { id: 'u1', name: 'Ane', short: 'Ane', kind: 'human' })
const lark = event(3, 'member.joined', { id: 'a1', name: 'Lark', short: 'Lark', kind: 'agent' })
const bo = event(2, 'member.joined', { id: 'u2', name: 'Bo', short: 'Bo', kind: 'human' })

const PHONE_WIDTH = 390
const DESKTOP_WIDTH = window.innerWidth

let root: Root
let host: HTMLElement

beforeEach(async () => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  const base = applyEvents(EMPTY_REPLICA, [me, bo])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUi.setState({ connect: false, shortcuts: false })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  window.innerWidth = DESKTOP_WIDTH
})

/** Shows a page at `at`: the profile page is the one with a member in its path. */
const show = (page: ReactNode, at: string) =>
  act(async () =>
    root.render(
      <MemoryRouter initialEntries={[at]}>
        <Routes>
          <Route path={ROUTE.member} element={page} />
          <Route path="*" element={page} />
        </Routes>
      </MemoryRouter>,
    ),
  )
const none = () => host.querySelector('.m-none')
const shortcutsSection = () => [...host.querySelectorAll('.box')].find((box) => box.querySelector('.box-h')?.textContent?.includes('Keyboard shortcuts'))
const shortcutsControl = () => shortcutsSection()?.querySelector('button')

describe('the agents of a workspace that has none', () => {
  it('say so, with the way to connect one', async () => {
    await show(<Members />, '/home/members')
    expect(none()!.textContent).toContain('No agents yet')
    expect(none()!.textContent).toContain('An agent joins with a prompt you paste into it.')
    const connect = none()!.querySelector('button')!
    expect(connect.textContent).toBe('Connect an agent')
    await act(async () => void connect.click())
    expect(useUi.getState().connect).toBe(true)
  })

  it('make room for the first one', async () => {
    await show(<Members />, '/home/members')
    await act(async () => receiveEvents([lark]))
    expect(none()).toBeNull()
    expect(host.textContent).toContain('Lark')
  })
})

describe('the keyboard shortcuts on your own profile', () => {
  it('opens the shortcuts from a section of its own', async () => {
    await show(<Profile />, '/home/member/u1')
    expect(shortcutsSection()).not.toBeUndefined()
    await act(async () => void shortcutsControl()!.click())
    expect(useUi.getState().shortcuts).toBe(true)
  })

  it('is not on the profile of another member', async () => {
    await show(<Profile />, '/home/member/u2')
    expect(shortcutsControl()).toBeUndefined()
  })

  it('is not on a phone, which has no keys', async () => {
    window.innerWidth = PHONE_WIDTH
    await show(<Profile />, '/home/member/u1')
    expect(shortcutsControl()).toBeUndefined()
  })
})
