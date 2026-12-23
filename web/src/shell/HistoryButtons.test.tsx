// @vitest-environment jsdom
import { act, StrictMode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { BrowserRouter, useNavigate, type NavigateFunction } from 'react-router'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { HistoryButtons, startHistory } from './HistoryButtons'

let root: Root
let host: HTMLElement
let navigate: NavigateFunction

function Page() {
  navigate = useNavigate()
  return <HistoryButtons />
}

/** The page as a load draws it: a reload keeps the entry's state, a new document has none. */
function load(state: unknown = window.history.state) {
  window.history.replaceState(state, '')
  startHistory()
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() =>
    root.render(
      <StrictMode>
        <BrowserRouter>
          <Page />
        </BrowserRouter>
      </StrictMode>,
    ),
  )
}

const unload = () => {
  act(() => root.unmount())
  host.remove()
}
const button = (name: string) => host.querySelector<HTMLButtonElement>(`[aria-label="${name}"]`)!
const open = () => ['Back', 'Forward'].filter((name) => !button(name).disabled)
const go = (to: string, options?: { replace: boolean }) => act(() => void navigate(to, options))

async function press(name: string) {
  const popped = new Promise((resolve) => window.addEventListener('popstate', resolve, { once: true }))
  await act(async () => {
    button(name).click()
    await popped
  })
}

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  load(null)
})
afterEach(unload)

describe('Back and Forward', () => {
  it('are off at the ends', async () => {
    expect(open()).toEqual([])
    go('/one')
    go('/two')
    expect(open()).toEqual(['Back'])

    await press('Back')
    expect(window.location.pathname).toBe('/one')
    expect(open()).toEqual(['Back', 'Forward'])
    await press('Back')
    expect(open()).toEqual(['Forward'])
    await press('Forward')
    expect(window.location.pathname).toBe('/one')
  })

  it('lose what was ahead to a new page, and keep it when a page only takes the place of this one', async () => {
    go('/one')
    go('/two')
    await press('Back')
    go('/instead', { replace: true })
    expect(open()).toEqual(['Back', 'Forward'])
    go('/new')
    expect(open()).toEqual(['Back'])
  })

  it('still know what is ahead after a reload, but not in a document that starts over', async () => {
    go('/one')
    await press('Back')
    unload()
    load()
    expect(open()).toEqual(['Forward'])
    unload()
    load(null)
    expect(open()).toEqual([])
  })
})
