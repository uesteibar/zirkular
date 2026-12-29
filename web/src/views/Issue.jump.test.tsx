// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi, type Mock } from 'vitest'
import { path } from '../shell/routes'
import { jumpToRequest } from './Issue'
import { LINE_ATTR, OPEN_LINE } from './BundleCard'

/** Every scroll with the options it was given. jsdom has no layout, so the scroll is recorded, not made. */
let scrolls: { el: Element; block: ScrollLogicalPosition | undefined }[]
let navigate: Mock<(to: string) => void>

beforeEach(() => {
  scrolls = []
  Element.prototype.scrollIntoView = function (this: Element, options?: ScrollIntoViewOptions | boolean) {
    scrolls.push({ el: this, block: typeof options === 'object' ? options.block : undefined })
  }
  Element.prototype.animate = vi.fn() as unknown as typeof Element.prototype.animate
  navigate = vi.fn<(to: string) => void>()
})
afterEach(() => {
  document.body.innerHTML = ''
})

/** A request's card on the page, as an activity block, `height` tall. */
function card(id: string, height: number) {
  const block = document.createElement('div')
  block.id = `req-${id}`
  block.className = 'block'
  block.appendChild(document.createElement('div')).className = 'card'
  Object.defineProperty(block, 'offsetHeight', { value: height })
  document.body.appendChild(block)
  return block
}

describe('a jump to a request (Answer on the banner)', () => {
  it.each([
    ['a card that fits the screen', 200],
    ['a card taller than the screen', window.innerHeight * 2],
  ])('brings the title of %s to the top of the scroll area', (_, height) => {
    const block = card('r1', height)
    jumpToRequest('r1', navigate)
    expect(scrolls).toHaveLength(1)
    expect(scrolls[0]!.el).toBe(block)
    expect(scrolls[0]!.block).toBe('start')
  })

  it('asks the bundle to open a line that is in a bundle, and does not scroll the page', () => {
    const line = document.createElement('div')
    line.id = 'req-r1'
    line.setAttribute(LINE_ATTR, 'r1')
    document.body.appendChild(line.appendChild(document.createElement('div')).parentElement!)
    const asked: string[] = []
    line.addEventListener(OPEN_LINE, (e) => asked.push((e as CustomEvent<{ id: string }>).detail.id))
    jumpToRequest('r1', navigate)
    expect(asked).toEqual(['r1'])
    expect(scrolls).toHaveLength(0)
  })

  it('opens the request on its own page when it is not on the page yet', () => {
    jumpToRequest('r9', navigate)
    expect(scrolls).toHaveLength(0)
    expect(navigate).toHaveBeenCalledWith(path.decisions('r9'))
  })
})
