// @vitest-environment jsdom
// @vitest-environment-options {"url": "https://zirkular.example.com/"}
/**
 * The desktop app's link script (desktop/src/links.js), run as it is. The test lives with the web's
 * because the desktop app has no JavaScript runner of its own. ci.yml skips a change to desktop/
 * alone, so desktop.yml runs this file too.
 */
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { beforeAll, describe, expect, test, vi } from 'vitest'

const SCRIPT = readFileSync(join(import.meta.dirname, '../../desktop/src/links.js'), 'utf8')

const ELSEWHERE = 'https://other.example.com/a'

interface Click {
  /** The link's attributes, as markup. */
  link?: string
  init?: MouseEventInit
  /** jsdom does not implement `isContentEditable`. */
  editable?: boolean
  handledByThePage?: boolean
}

const open = vi.fn<Window['open']>()
let prevented = false

// Once, as the app injects it: before the page's own scripts.
beforeAll(() => {
  window.open = open
  new Function(SCRIPT)()
  addEventListener('click', (event) => {
    prevented = event.defaultPrevented
    // jsdom cannot follow a link.
    event.preventDefault()
  })
})

/** Clicks a link on the server's page: what the script did with it. */
function click({ link = `href="${ELSEWHERE}"`, init, editable, handledByThePage }: Click) {
  open.mockClear()
  document.body.innerHTML = `<a ${link}><b>text</b></a>`
  const anchor = document.querySelector('a')!
  if (editable) Object.defineProperty(anchor, 'isContentEditable', { value: true })
  if (handledByThePage) anchor.addEventListener('click', (event) => event.preventDefault())
  document.querySelector('b')!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, ...init }))
  return { opened: open.mock.calls, prevented }
}

const newWindow = (url: string) => ({ opened: [[url, '_blank', 'noopener,noreferrer']], prevented: true })

describe('a link to another site opens a new window, which the app gives to the default app', () => {
  test.each<[string, Click, string]>([
    ['with no target', {}, ELSEWHERE],
    ['with target _self', { link: `href="${ELSEWHERE}" target="_self"` }, ELSEWHERE],
    ['as a written body has it', { link: `href="${ELSEWHERE}" target="_blank" rel="noreferrer noopener"` }, ELSEWHERE],
    ['to mail, with target _blank', { link: 'href="mailto:a@example.com" target="_blank"' }, 'mailto:a@example.com'],
    ['with ⌘', { init: { metaKey: true } }, ELSEWHERE],
    ['with Ctrl', { init: { ctrlKey: true } }, ELSEWHERE],
    ['with Shift', { init: { shiftKey: true } }, ELSEWHERE],
    ['with Alt', { init: { altKey: true } }, ELSEWHERE],
  ])('%s', (_, how, url) => {
    expect(click(how)).toEqual(newWindow(url))
  })
})

describe('every other click stays the page’s', () => {
  test.each<[string, Click]>([
    ['a link to this server', { link: 'href="/ZIR-1"' }],
    ['a link to this server in a new window', { link: 'href="/api/files/1/a.png" target="_blank"' }],
    ['a download', { link: `href="${ELSEWHERE}" download` }],
    ['a link in editable text', { editable: true }],
    ['a link with a target of its own', { link: `href="${ELSEWHERE}" target="preview"` }],
    ['a click the page already handled', { handledByThePage: true }],
    ['another button', { init: { button: 1 } }],
  ])('%s', (_, how) => {
    const { opened, prevented } = click(how)
    expect(opened).toEqual([])
    expect(prevented).toBe(how.handledByThePage ?? false)
  })
})
