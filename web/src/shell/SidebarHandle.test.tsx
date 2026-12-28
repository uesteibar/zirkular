// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { useUi } from '../ui/state'
import { SidebarHandle } from './SidebarHandle'
import { SIDEBAR_MAX_WIDTH } from './sidebarWidth'

const START = 60
const WIDTH = 244
const EDGE = START + WIDTH

let root: Root
let host: HTMLElement

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  // jsdom has no layout and captures no pointer.
  HTMLElement.prototype.setPointerCapture = () => {}
  HTMLElement.prototype.getBoundingClientRect = () => new DOMRect(START, 42, WIDTH, 700)
  useUi.setState({ sideWidth: WIDTH, sideRail: false })
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
  act(() =>
    root.render(
      <>
        <aside />
        <SidebarHandle />
      </>,
    ),
  )
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

const pointer = (type: string, x: number) =>
  act(() => void host.querySelector('.side-handle')!.dispatchEvent(new MouseEvent(type, { bubbles: true, clientX: x })))
const side = () => ({ width: useUi.getState().sideWidth, rail: useUi.getState().sideRail })
const tip = () => host.querySelector('.side-drag-tip')!.textContent

describe('the edge of a sidebar that does not start at the left of the window', () => {
  it('follows the pointer, and says so', () => {
    pointer('pointerdown', EDGE + 1)
    pointer('pointermove', EDGE + 21)
    expect(side()).toEqual({ width: WIDTH + 20, rail: false })
    expect(tip()).toBe(`${WIDTH + 20} px`)

    pointer('pointermove', START + SIDEBAR_MAX_WIDTH + 1)
    expect(tip()).toBe(`${SIDEBAR_MAX_WIDTH} px`)
    pointer('pointermove', START + SIDEBAR_MAX_WIDTH + 2)
    expect(tip()).toBe(`${SIDEBAR_MAX_WIDTH} px · max`)

    pointer('pointermove', START + 60)
    expect(side().rail).toBe(true)
  })
})
