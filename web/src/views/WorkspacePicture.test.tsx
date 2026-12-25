// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Workspace } from '../api'
import { useSession } from '../session'
import { forgetWorkspaces, openWorkspace, setWorkspaces, useWorkspaces } from '../shell/workspaces'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { WorkspaceSettings } from './WorkspaceSettings'

const PICTURE = 'data:image/png;base64,iVBORw0KGgo='

vi.mock('./squareImage', async (original) => ({
  ...(await original<typeof import('./squareImage')>()),
  squareImage: vi.fn(async () => PICTURE),
}))

const acme: Workspace = { id: 'w1', slug: 'acme', name: 'Acme', role: 'owner', owners: ['m1'] }

let root: Root
let host: HTMLElement

function show(workspace: Workspace) {
  setWorkspaces([workspace])
  openWorkspace(workspace)
  act(() =>
    root.render(
      <MemoryRouter>
        <WorkspaceSettings />
      </MemoryRouter>,
    ),
  )
}

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  useSession.setState({ member: { id: 'm1', name: 'Mara' } as never })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  vi.spyOn(api, 'updateWorkspace').mockImplementation(async (_, body) => {
    const now = useWorkspaces.getState().list[0]
    const avatar_image = body.avatar_image === undefined ? now.avatar_image : (body.avatar_image ?? undefined)
    return { events: [], workspace: { ...now, avatar_image } }
  })
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  forgetWorkspaces()
  resetToasts()
  vi.restoreAllMocks()
})

const row = () => host.querySelector<HTMLElement>('.ws-picture')!
const button = (text: string) => [...row().querySelectorAll('button')].find((b) => b.textContent === text)!
const chipPicture = () => row().querySelector('.ws-chip img')?.getAttribute('src')

async function choose() {
  const input = row().parentElement!.querySelector<HTMLInputElement>('input[type=file]')!
  Object.defineProperty(input, 'files', { configurable: true, value: [new File(['x'], 'a.png', { type: 'image/png' })] })
  await act(async () => void input.dispatchEvent(new Event('change', { bubbles: true })))
}

function type(input: HTMLInputElement, value: string) {
  act(() => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
}

describe('the picture of a workspace in its settings', () => {
  it('is saved as soon as an owner picks it, and leaves a half-typed name alone', async () => {
    show(acme)
    expect(chipPicture()).toBeUndefined()
    expect(button('Add picture')).toBeDefined()
    type(host.querySelector<HTMLInputElement>('.ws-in')!, 'Acme Lab')

    await choose()

    expect(api.updateWorkspace).toHaveBeenCalledWith('acme', { avatar_image: PICTURE })
    expect(chipPicture()).toBe(PICTURE)
    expect(button('Change picture')).toBeDefined()
    expect(host.querySelector<HTMLInputElement>('.ws-in')!.value).toBe('Acme Lab')
  })

  it('goes back to the letter when an owner removes it, with an Undo', async () => {
    show({ ...acme, avatar_image: PICTURE })

    await act(async () => button('Remove').click())

    expect(api.updateWorkspace).toHaveBeenCalledWith('acme', { avatar_image: null })
    expect(chipPicture()).toBeUndefined()
    expect(row().querySelector('.ws-chip')!.textContent).toBe('A')

    await act(async () => lastToast()!.undo!())

    expect(chipPicture()).toBe(PICTURE)
  })

  it('says under the row why it was not saved', async () => {
    vi.mocked(api.updateWorkspace).mockRejectedValue(new ApiError(422, 'invalid', 'the image is too large'))
    show(acme)

    await choose()

    expect(host.querySelector('[role=alert]')!.textContent).toBe('the image is too large')
    expect(chipPicture()).toBeUndefined()
  })

  it('is read only for a member', () => {
    show({ ...acme, role: 'member', avatar_image: PICTURE })

    expect(chipPicture()).toBe(PICTURE)
    expect(row().querySelectorAll('button')).toHaveLength(0)
    expect(row().textContent).toBe('Picture')
  })
})
