// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, useLocation } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { api, type Landed } from '../api'
import { useSession } from '../session'
import { Signup } from './Signup'

const workspace = { id: 'w1', slug: 'nora', name: 'Nora', role: 'owner' as const, owners: [] }
const DESKTOP_PX = 1024
const PHONE_PX = 390

let root: Root
let host: HTMLElement
let at = ''
function Where() {
  at = useLocation().pathname
  return null
}

beforeEach(() => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  useSession.setState({ status: 'signed-out', member: null })
  vi.spyOn(api, 'signupOpen').mockResolvedValue(true)
  vi.spyOn(api, 'signUp').mockResolvedValue({ id: 'u1', name: 'Nora Vidal', workspace: workspace.slug, workspaces: [workspace] } as unknown as Landed)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  window.innerWidth = DESKTOP_PX
  vi.restoreAllMocks()
})

it.each([
  ['the projects, behind the first steps, on a desktop', DESKTOP_PX, '/nora/projects'],
  ['the Inbox, on a phone', PHONE_PX, '/nora/decisions'],
])('a new person lands on %s', async (_, width, page) => {
  window.innerWidth = width
  await act(async () => {
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
    root.render(
      <MemoryRouter initialEntries={['/signup']}>
        <Where />
        <Signup />
      </MemoryRouter>,
    )
  })
  await act(async () => {
    const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
    for (const input of host.querySelectorAll('input')) {
      set.call(input, input.type === 'email' ? 'nora@example.com' : 'a long pass phrase')
      input.dispatchEvent(new Event('input', { bubbles: true }))
    }
  })
  await act(async () => host.querySelector('form')!.requestSubmit())
  expect(at).toBe(page)
})
