// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import { OFFLINE_GRACE_MS, OfflineSign } from './OfflineSign'

let root: Root
let host: HTMLElement

function draw(pathname = '/home/project/p1/board') {
  act(() =>
    root.render(
      <MemoryRouter key={pathname} initialEntries={[pathname]}>
        <OfflineSign at="bar" />
      </MemoryRouter>,
    ),
  )
}
const sign = () => host.querySelector('[role="status"]')?.textContent?.trim() ?? null
const replica = (to: Partial<ReturnType<typeof useReplica.getState>>) => act(() => useReplica.setState(to))
const wait = (ms: number) => act(() => void vi.advanceTimersByTime(ms))
const open = () => replica({ phase: 'ready', live: true })
const drop = () => replica({ live: false })

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  vi.useFakeTimers()
  useSession.setState({ status: 'signed-in' })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  act(() => useSession.setState({ status: 'signed-out' }))
  replica({ phase: 'cold', live: false })
  vi.useRealTimers()
})

describe('the offline sign', () => {
  it('comes once the stream has been down for more than a moment, and goes as soon as it is back', () => {
    draw()
    open()
    drop()
    wait(OFFLINE_GRACE_MS - 1)
    expect(sign()).toBeNull()
    wait(1)
    expect(sign()).toBe('Offline')
    replica({ live: true })
    expect(sign()).toBeNull()
  })

  it('never shows for a short drop', () => {
    draw()
    open()
    drop()
    wait(OFFLINE_GRACE_MS - 1)
    replica({ live: true })
    wait(OFFLINE_GRACE_MS)
    expect(sign()).toBeNull()
  })

  it('does not show while a page loads, and does when what was kept is shown without a stream', () => {
    draw()
    replica({ phase: 'loading', live: false })
    wait(OFFLINE_GRACE_MS * 2)
    expect(sign()).toBeNull()
    replica({ phase: 'ready' })
    wait(OFFLINE_GRACE_MS)
    expect(sign()).toBe('Offline')
  })

  it('stays put while another workspace opens with the line still down', () => {
    draw()
    open()
    drop()
    wait(OFFLINE_GRACE_MS)
    replica({ phase: 'cold' })
    expect(sign()).toBe('Offline')
    replica({ phase: 'loading' })
    replica({ phase: 'ready' })
    expect(sign()).toBe('Offline')
  })

  it('leaves it to the Pulse on the Pulse, which says as of when', () => {
    open()
    drop()
    wait(OFFLINE_GRACE_MS)
    draw('/home/pulse')
    expect(sign()).toBeNull()
    draw('/home/decisions')
    expect(sign()).toBe('Offline')
  })

  it('starts over after a sign-out', () => {
    open()
    drop()
    wait(OFFLINE_GRACE_MS)
    act(() => useSession.setState({ status: 'signed-out' }))
    act(() => useSession.setState({ status: 'signed-in' }))
    draw()
    expect(sign()).toBeNull()
  })
})
