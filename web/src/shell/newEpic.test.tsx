// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../api'
import { NewEpicHost } from './EpicUi'
import { closeNewEpic, openNewEpic } from './epics'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

let root: Root

beforeEach(async () => {
  root = createRoot(document.body.appendChild(document.createElement('div')))
  await act(async () => root.render(<MemoryRouter><NewEpicHost /></MemoryRouter>))
})

afterEach(async () => {
  await act(async () => (closeNewEpic(), root.unmount()))
  document.body.innerHTML = ''
  vi.restoreAllMocks()
})

const open = () => act(async () => openNewEpic({ projectId: 'p1', anchor: null }))
const name = (value: string) =>
  act(async () => {
    const input = document.querySelector<HTMLInputElement>('[aria-label="Name"]')!
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
const create = () => act(async () => [...document.querySelectorAll('button')].find((b) => b.textContent!.startsWith('Create epic'))!.click())

describe('the key a new epic is sent with (law 40)', () => {
  it('lives as long as the dialog holds the text', async () => {
    const send = vi.spyOn(api, 'createEpic').mockRejectedValue(new TypeError('Failed to fetch'))
    const keys = () => send.mock.calls.map((c) => c[2])
    await open()
    await name('Billing')
    await create()
    await create()
    await name('Billing 2')
    await create()
    await act(async () => closeNewEpic())
    await open()
    await name('Billing 2')
    await create()
    const [first, again, changed, reopened] = keys()
    expect(first).toEqual(expect.any(String))
    expect(again).toBe(first)
    expect(changed).not.toBe(first)
    expect(reopened).not.toBe(changed)
  })
})
