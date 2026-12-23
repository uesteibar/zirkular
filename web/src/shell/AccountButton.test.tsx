// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useSession } from '../session'
import { closeMenu, useMenu } from '../ui/menu'
import { useAppWindow } from './appWindow'
import { AccountButton } from './Sidebar'

const CHANGE_SERVER = 'Change server…'

let root: Root
let host: HTMLElement

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  useSession.setState({ member: { id: 'm1', name: 'Mara' } as never })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() =>
    root.render(
      <MemoryRouter>
        <AccountButton active={false} />
      </MemoryRouter>,
    ),
  )
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  closeMenu()
  useMenu.setState({ lastClosed: null })
  vi.unstubAllGlobals()
})

const labelsIn = (os: 'mac' | 'linux' | null) => {
  act(() => useAppWindow.setState({ os }))
  act(() => host.querySelector('button')!.click())
  return useMenu.getState().menu!.items.map((x) => x.label)
}

describe('the account menu', () => {
  it('changes the server in the Linux app, whose window has no menu of its own', () => {
    const invoke = vi.fn(() => Promise.resolve())
    vi.stubGlobal('__TAURI_INTERNALS__', { invoke })
    expect(labelsIn('linux')).toContain(CHANGE_SERVER)

    const { items, onPick } = useMenu.getState().menu!
    act(() => void onPick(items.find((x) => x.label === CHANGE_SERVER)!.id))
    expect(invoke.mock.calls).toEqual([['change_server']])
  })

  it.each([null, 'mac'] as const)('leaves that out elsewhere (%s)', (os) => {
    expect(labelsIn(os)).not.toContain(CHANGE_SERVER)
  })
})
