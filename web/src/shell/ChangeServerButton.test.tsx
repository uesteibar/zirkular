// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useReplica } from '../replica/store'
import { AuthFrame } from '../screens/Login'
import { useAppWindow } from './appWindow'
import { Shell } from './Shell'

let root: Root
let host: HTMLElement

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  useAppWindow.setState({ os: null })
  useReplica.setState({ phase: 'loading' })
  vi.unstubAllGlobals()
})

/** Every page that has no account menu. The sign-in, sign-up and invite pages are all the one frame. */
const PAGES = {
  'the sign-in page': () => <AuthFrame title="Sign in">{null}</AuthFrame>,
  'the page of a workspace that cannot load': () => {
    useReplica.setState({ phase: 'failed' })
    return <Shell />
  },
}

const button = () => [...host.querySelectorAll('button')].find((b) => b.textContent === 'Change server…')

describe.each(Object.entries(PAGES))('%s', (_, page) => {
  const open = (os: 'mac' | 'linux' | null) => {
    useAppWindow.setState({ os })
    act(() => root.render(<MemoryRouter>{page()}</MemoryRouter>))
  }

  it('changes the server in the Linux app, whose menu bar is hidden', () => {
    const invoke = vi.fn(() => Promise.resolve())
    vi.stubGlobal('__TAURI_INTERNALS__', { invoke })
    open('linux')

    act(() => button()!.click())
    expect(invoke.mock.calls).toEqual([['change_server']])
  })

  it.each([null, 'mac'] as const)('leaves that out elsewhere (%s)', (os) => {
    open(os)
    expect(button()).toBeUndefined()
  })
})
