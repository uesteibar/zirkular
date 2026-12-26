// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { installLayers } from './layers'

let uninstall: () => void
const html = (markup: string) => document.body.insertAdjacentHTML('beforeend', markup)
const el = (sel: string) => document.querySelector<HTMLElement>(sel)!
const press = (on: Element, key = 'Enter', shiftKey = false) => {
  const e = new KeyboardEvent('keydown', { key, shiftKey, bubbles: true, cancelable: true })
  on.dispatchEvent(e)
  return e
}
/**
 * The observer runs as a microtask and queues the return as a timer. Ours is queued behind both, so
 * it fires after the return however late they run.
 */
const settle = async () => {
  await Promise.resolve()
  await new Promise((r) => setTimeout(r))
}
/** Opens a layer as a key press on `from` does, with the focus moved into it. */
async function open(from: string, markup: string, focus?: string) {
  el(from).focus()
  press(el(from))
  html(markup)
  if (focus) el(focus).focus()
  await settle()
}
const close = async (sel: string) => {
  el(sel).remove()
  await settle()
}
const focused = () => document.activeElement as HTMLElement

const MENU = '<div class="menu" role="dialog" id="menu"><input id="q"></div>'
const DIALOG = '<div role="dialog" aria-modal="true" id="dlg"><input id="first"><button id="last">ok</button></div>'

beforeEach(() => {
  document.body.innerHTML = `
    <main id="main" class="content">
      <button id="opener">open</button>
      <input id="field">
      <div class="kcard" data-key="A-1" tabindex="0"><button data-menu="status" id="s1">s</button></div>
    </main>`
  uninstall = installLayers()
})
afterEach(() => {
  uninstall()
  vi.unstubAllGlobals()
})

describe('where the focus goes when a layer closes', () => {
  it('goes back to what opened it', async () => {
    await open('#opener', MENU, '#q')
    await close('#menu')
    expect(focused().id).toBe('opener')
  })

  it('stays where a pick put it', async () => {
    await open('#opener', MENU, '#q')
    el('#field').focus()
    await close('#menu')
    expect(focused().id).toBe('field')
  })

  it('finds the same control of the same issue when the card was drawn again', async () => {
    await open('#s1', MENU, '#q')
    el('.kcard').remove()
    el('#main').insertAdjacentHTML('beforeend', '<div class="kcard" data-key="A-1" tabindex="0"><button data-menu="status" id="s2">s</button></div>')
    await close('#menu')
    expect(focused().id).toBe('s2')
  })

  it('follows a card that is drawn again after the focus was back', async () => {
    await open('#s1', MENU, '#q')
    await close('#menu')
    el('.kcard').remove()
    el('#main').insertAdjacentHTML('beforeend', '<div class="kcard content" data-key="A-1" tabindex="0"><button data-menu="status" id="s3">s</button></div>')
    await settle()
    expect(focused().id).toBe('s3')
  })

  it('passes over a copy of the control that is not shown', async () => {
    await open('#s1', MENU, '#q')
    el('.kcard').remove()
    el('#main').insertAdjacentHTML('beforeend', '<div data-key="A-1"><button data-menu="status" id="hidden">s</button><button data-menu="status" id="shown">s</button></div>')
    el('#hidden').checkVisibility = () => false
    await close('#menu')
    expect(focused().id).toBe('shown')
  })

  it('goes back after a press on a row of the menu that opened a dialog', async () => {
    await open('#opener', '<div class="menu" role="dialog" id="menu"><div id="row">Waiting</div></div>')
    el('#row').dispatchEvent(new MouseEvent('pointerdown', { bubbles: true }))
    el('#menu').remove()
    html(DIALOG)
    await settle()
    await close('#dlg')
    expect(focused().id).toBe('opener')
  })

  it('goes to the page content when the issue is gone', async () => {
    await open('#s1', MENU, '#q')
    el('.kcard').remove()
    await close('#menu')
    expect(focused().id).toBe('main')
  })

  it('goes to the marked control, for a menu opened by a shortcut', async () => {
    el('#s1').setAttribute('data-menu-open', '')
    press(document.body, 's')
    html(MENU)
    el('#q').focus()
    await settle()
    el('#s1').removeAttribute('data-menu-open')
    await close('#menu')
    expect(focused().id).toBe('s1')
  })

  it('after a menu that opened a dialog, goes to the control of the menu', async () => {
    await open('#opener', MENU, '#q')
    press(el('#q'))
    el('#menu').remove()
    html(DIALOG)
    el('#first').focus()
    await settle()
    expect(focused().id).toBe('first')
    await close('#dlg')
    expect(focused().id).toBe('opener')
  })

  it('leaves another page alone', async () => {
    await open('#opener', MENU, '#q')
    window.history.pushState(null, '', '/elsewhere')
    await close('#menu')
    expect(focused()).toBe(document.body)
    window.history.pushState(null, '', '/')
  })

  it('never gives a text field back on touch', async () => {
    vi.stubGlobal('matchMedia', () => ({ matches: true }))
    await open('#field', MENU, '#q')
    await close('#menu')
    expect(focused()).toBe(document.body)
  })
})

describe('Tab in a dialog', () => {
  it.each([
    ['#last', false, 'first'],
    ['#first', true, 'last'],
    ['#opener', false, 'first'],
  ])('from %s (shift %s) lands on #%s', async (from, shift, to) => {
    await open('#opener', DIALOG)
    el(from).focus()
    expect(press(el(from), 'Tab', shift).defaultPrevented).toBe(true)
    expect(focused().id).toBe(to)
  })

  it('is left to the browser between two controls', async () => {
    await open('#opener', DIALOG, '#first')
    expect(press(el('#first'), 'Tab').defaultPrevented).toBe(false)
  })

  it('is left to whoever already took the key', async () => {
    await open('#opener', DIALOG, '#last')
    el('#last').addEventListener('keydown', (e) => e.preventDefault())
    press(el('#last'), 'Tab')
    expect(focused().id).toBe('last')
  })

  it('stays in a picker opened from the dialog', async () => {
    await open('#opener', DIALOG, '#first')
    await open('#last', '<div role="dialog" id="pick"><button id="p1">1</button><button id="p2">2</button></div>', '#p2')
    press(el('#p2'), 'Tab')
    expect(focused().id).toBe('p1')
  })

  it('is held by the top one of two', async () => {
    await open('#opener', DIALOG, '#last')
    await open('#last', '<div role="dialog" aria-modal="true" id="over"><button id="o1">1</button></div>', '#o1')
    press(el('#o1'), 'Tab')
    expect(focused().id).toBe('o1')
  })
})
