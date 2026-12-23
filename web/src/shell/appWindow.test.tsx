// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { FULLSCREEN_EVENT, startAppWindow, useAppWindow, windowHandle, type AppWindow } from './appWindow'

type AppGlobals = {
  __ZIRKULAR_APP__?: { topBar: number; os: 'mac' | 'linux'; fullscreen: boolean }
  __TAURI_INTERNALS__?: { invoke: (command: string) => Promise<unknown> }
}

const globals = window as unknown as AppGlobals
const BROWSER: AppWindow = { os: null, topBar: false, fullscreen: false }

let stop: () => void

/** An app that offers these commands and refuses the others, as Tauri does. */
function inApp(app: AppGlobals['__ZIRKULAR_APP__'], offered: string[]) {
  const calls: string[] = []
  globals.__ZIRKULAR_APP__ = app
  globals.__TAURI_INTERNALS__ = {
    invoke: (command) => {
      calls.push(command)
      return offered.includes(command) ? Promise.resolve(null) : Promise.reject(new Error(`${command} not allowed. Command not found`))
    },
  }
  return calls
}

const NEW_APP = ['use_top_bar', 'move_window', 'zoom_window', 'change_server']
const settled = () => new Promise((resolve) => setTimeout(resolve))
const roomForButtons = () => document.documentElement.classList.contains('win-buttons')

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  useAppWindow.setState(BROWSER)
  stop = () => {}
})

afterEach(() => {
  stop()
  delete globals.__ZIRKULAR_APP__
  delete globals.__TAURI_INTERNALS__
})

describe('the window that the page is in', () => {
  it.each([
    ['a Mac app', { topBar: 1, os: 'mac', fullscreen: false }, true],
    ['a Mac app in full screen', { topBar: 1, os: 'mac', fullscreen: true }, false],
    ['a Linux app', { topBar: 1, os: 'linux', fullscreen: false }, false],
  ] as const)('%s hands over its title bar, and has room for the window buttons at once', async (_, app, room) => {
    const calls = inApp(app, NEW_APP)
    stop = startAppWindow()

    expect(roomForButtons()).toBe(room)
    expect(useAppWindow.getState()).toEqual({ os: app.os, topBar: true, fullscreen: app.fullscreen })
    await settled()
    expect(calls).toEqual(['use_top_bar'])
    expect(roomForButtons()).toBe(room)
  })

  it.each([
    ['a browser', () => []],
    ['an app from before the top bar', () => inApp(undefined, [])],
  ])('%s keeps its own title bar', (_, open) => {
    const calls = open()
    stop = startAppWindow()

    expect(useAppWindow.getState()).toEqual(BROWSER)
    expect(roomForButtons()).toBe(false)
    expect(calls).toEqual([])
  })

  it('gives the room back when the app keeps its title bar', async () => {
    inApp({ topBar: 1, os: 'mac', fullscreen: false }, [])
    stop = startAppWindow()
    await settled()

    expect(roomForButtons()).toBe(false)
    expect(useAppWindow.getState().topBar).toBe(false)
  })

  it('follows the window into full screen and out of it', () => {
    inApp({ topBar: 1, os: 'mac', fullscreen: false }, NEW_APP)
    stop = startAppWindow()
    const turn = (on: boolean) => window.dispatchEvent(new CustomEvent(FULLSCREEN_EVENT, { detail: on }))

    turn(true)
    expect(roomForButtons()).toBe(false)
    turn(false)
    expect(roomForButtons()).toBe(true)
  })
})

describe('an empty part of the bar', () => {
  let root: Root
  let bar: HTMLElement

  beforeEach(() => {
    const host = document.createElement('div')
    document.body.append(host)
    root = createRoot(host)
    act(() =>
      root.render(
        <div id="bar" {...windowHandle}>
          <button>
            <i />
          </button>
        </div>,
      ),
    )
    bar = host.querySelector('#bar')!
  })

  afterEach(() => act(() => root.unmount()))

  const mouse = (on: EventTarget, type: string, x = 0, button = 0) =>
    on.dispatchEvent(new MouseEvent(type, { bubbles: true, clientX: x, clientY: 0, button }))

  /** A press on `on` that goes `far` pixels to the right, a few at a time, and lets go. */
  function drag(on: Element, far: number, button = 0) {
    mouse(on, 'pointerdown', 0, button)
    for (let x = 1; x <= far; x++) mouse(window, 'pointermove', x)
    mouse(window, 'pointerup', far)
  }

  it('moves the window once per drag, and zooms it on a double click', () => {
    const calls = inApp({ topBar: 1, os: 'mac', fullscreen: false }, NEW_APP)
    stop = startAppWindow()
    drag(bar, 40)
    drag(bar, 40)
    mouse(bar, 'dblclick')

    expect(calls).toEqual(['use_top_bar', 'move_window', 'move_window', 'zoom_window'])
  })

  it('leaves the window alone for a click, another mouse button, and anything on a control', () => {
    const calls = inApp({ topBar: 1, os: 'mac', fullscreen: false }, NEW_APP)
    stop = startAppWindow()
    drag(bar, 1)
    drag(bar, 40, 2)
    drag(bar.querySelector('i')!, 40)
    mouse(bar.querySelector('i')!, 'dblclick')
    mouse(window, 'pointermove', 90)

    expect(calls).toEqual(['use_top_bar'])
  })

  it('does nothing in an app that has a title bar of its own', () => {
    const calls = inApp(undefined, NEW_APP)
    stop = startAppWindow()
    drag(bar, 40)
    mouse(bar, 'dblclick')

    expect(calls).toEqual([])
  })
})
