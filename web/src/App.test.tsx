// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SERVER_UNREACHABLE } from './api'
import { App } from './App'
import { useReplica } from './replica/store'
import { sessionLost, useSession } from './session'
import { Shell } from './shell/Shell'

let root: Root
let host: HTMLElement

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  useSession.setState({ status: 'loading', member: null, busy: false, error: null })
  vi.stubGlobal('fetch', () => Promise.reject(new TypeError('Failed to fetch')))
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  sessionLost()
  useReplica.setState({ phase: 'cold', error: null })
  vi.unstubAllGlobals()
})

const page = () => ({ title: host.querySelector('h1')?.textContent, asksForAPassword: !!host.querySelector('input[type="password"]') })

describe('with nothing kept and no server', () => {
  it('says the server cannot be reached, and does not ask anyone to sign in', async () => {
    await act(async () => root.render(<App />))
    expect(page()).toEqual({ title: 'Cannot reach the server', asksForAPassword: false })
  })

  it('says the same of a workspace that could not be read', () => {
    useReplica.setState({ phase: 'failed', error: SERVER_UNREACHABLE })
    act(() =>
      root.render(
        <MemoryRouter>
          <Shell />
        </MemoryRouter>,
      ),
    )
    expect(page().title).toBe('Cannot reach the server')
  })
})
