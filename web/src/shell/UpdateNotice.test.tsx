// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, type UpdateNotice } from '../api'
import { QUIET_FOCUS_ATTR } from '../ui/layers'
import { UpdateCardHost, UpdateLine } from './UpdateNotice'
import { useUpdate } from './useUpdate'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const COMPOSE = 'docker compose pull && docker compose up -d'
const notice = (over: Partial<UpdateNotice> = {}): UpdateNotice => ({
  current: '0.2.0',
  newest: '0.3.0',
  notes: 'https://github.com/acme/notes/0.3.0',
  command: 'zirkular update',
  releases: [],
  ...over,
})

let root: Root
let host: HTMLDivElement
const DAY = 24 * 60 * 60 * 1000

/** The app as it loads, with `answer` to its question. */
async function load(answer: () => Promise<UpdateNotice | null>) {
  const asked = vi.spyOn(api, 'update').mockImplementation(answer)
  await act(async () =>
    root.render(
      <>
        <UpdateLine />
        <UpdateCardHost />
      </>,
    ),
  )
  return asked
}
const line = () => host.querySelector<HTMLButtonElement>('button')
const card = () => document.querySelector('[role="dialog"]')
const click = (el: Element) => act(async () => void el.dispatchEvent(new MouseEvent('click', { bubbles: true })))
const button = (name: string) => [...card()!.querySelectorAll('button')].find((b) => b.textContent?.trim() === name)!

beforeEach(() => {
  window.matchMedia ??= (() => ({ matches: false, addEventListener() {}, removeEventListener() {} })) as never
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  useUpdate.setState(useUpdate.getInitialState(), true)
  localStorage.clear()
  vi.restoreAllMocks()
  vi.useRealTimers()
})

describe('the line about a newer release', () => {
  it('names the version and opens a card that says what to run', async () => {
    await load(async () => notice())
    expect(line()?.textContent?.trim()).toBe('Update to 0.3.0')
    expect(card()).toBeNull()

    await click(line()!)
    const text = card()!.textContent
    expect(text).toContain('Zirkular server 0.3.0 is out')
    expect(text).toContain('This server runs 0.2.0. To update, run this on it:')
    expect(text).toContain('zirkular update')
    const link = card()!.querySelector('a')!
    expect([link.textContent, link.href, link.target, link.rel]).toEqual(['What’s new', 'https://github.com/acme/notes/0.3.0', '_blank', 'noreferrer'])
  })

  const views = { version: '0.4.0', date: '2020-01-02', changes: [{ title: 'Saved views', text: 'Keep filters as a tab.' }], fixes: true }
  const fixes = { version: '0.3.1', date: '2019-12-30', changes: [], fixes: true }

  it('says what the newer release brings, above the command and in place of the link', async () => {
    await load(async () => notice({ newest: '0.4.0', releases: [views] }))
    await click(line()!)
    const text = card()!.textContent!
    expect(card()!.querySelector('h3')!.textContent).toBe('Jan 2, 2020')
    expect(text).toContain('Saved viewsKeep filters as a tab.And a bunch of bug fixes.')
    expect(text.indexOf('Saved views')).toBeLessThan(text.indexOf('To update, run this on it:'))
    expect(card()!.querySelector('a')).toBeNull()
  })

  it('names each release when there are several', async () => {
    await load(async () => notice({ newest: '0.4.0', releases: [views, fixes] }))
    await click(line()!)
    expect([...card()!.querySelectorAll('h3')].map((h) => h.textContent)).toEqual(['Server 0.4.0 · Jan 2, 2020', 'Server 0.3.1 · Dec 30, 2019'])
  })

  it('its list takes the focus without a ring, so that it shows none when it opens', async () => {
    await load(async () => notice({ newest: '0.4.0', releases: [views] }))
    await click(line()!)
    const list = card()!.querySelector('.wn-list')!
    expect([document.activeElement === list, list.hasAttribute(QUIET_FOCUS_ATTR)]).toEqual([true, true])
  })

  it('copies the command of the container image', async () => {
    const writeText = vi.fn(async () => {})
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    await load(async () => notice({ command: COMPOSE }))
    await click(line()!)
    expect(card()!.textContent).toContain(COMPOSE)
    await click(button('Copy'))
    expect(writeText).toHaveBeenCalledWith(COMPOSE)
  })

  it('closes on Escape and gives the focus back to the line', async () => {
    await load(async () => notice())
    await click(line()!)
    await act(async () => void document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })))
    expect(card()).toBeNull()
    expect(document.activeElement).toBe(line())
  })

  it('stays hidden for that version on this device, and shows the next one', async () => {
    await load(async () => notice())
    await click(line()!)
    await click(button('Hide this version'))
    expect([line(), card()]).toEqual([null, null])

    useUpdate.setState(useUpdate.getInitialState(), true)
    act(() => root.unmount())
    root = createRoot(host)
    await load(async () => notice())
    expect(line()).toBeNull()

    await act(async () => useUpdate.setState({ notice: notice({ newest: '0.4.0' }) }))
    expect(line()?.textContent?.trim()).toBe('Update to 0.4.0')
  })

  it.each([
    ['nothing to tell', async () => null],
    ['an error', async () => Promise.reject(new Error('down'))],
  ])('shows nothing on %s', async (_, answer) => {
    await load(answer)
    expect(host.innerHTML).toBe('')
  })

  it('asks again when the tab comes back after a day, not before', async () => {
    vi.useFakeTimers({ toFake: ['Date'] })
    const asked = await load(async () => null)
    const comeBack = () => act(async () => void document.dispatchEvent(new Event('visibilitychange')))

    vi.setSystemTime(Date.now() + DAY - 1000)
    await comeBack()
    expect(asked).toHaveBeenCalledTimes(1)

    asked.mockResolvedValue(notice())
    vi.setSystemTime(Date.now() + 2000)
    await comeBack()
    expect(asked).toHaveBeenCalledTimes(2)
    expect(line()?.textContent?.trim()).toBe('Update to 0.3.0')
  })
})
