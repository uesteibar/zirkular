// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, it } from 'vitest'
import type { AgentRequest, AnswerDraft } from '../../replica/types'
import { DecisionBody } from './Detail'
import { forgetDrafts } from './draft'

/** The server numbers the options of each block when the agent names none, so both questions have a 1 and a 2. */
const variants = (id: string, what: string) => ({
  type: 'variants' as const,
  id,
  options: ['1', '2'].map((o) => ({ id: o, label: `${what} ${o}`, image: `${id}-${o}` })),
})
const r: AgentRequest = {
  id: 'r1',
  issue_key: 'ACM-1',
  from: 'a1',
  to: 'u1',
  title: 'Which?',
  blocks: [variants('page', 'Page'), variants('logo', 'Logo')],
  state: 'pending',
  answer: null,
  created_at: 0,
}

let root: Root
let sent: AnswerDraft | null
const viewer = () => document.querySelector('.rq-viewer')!
const shown = () => viewer().querySelector('.rq-viewer-stage img')?.getAttribute('src') ?? ''
const marked = () => !!viewer().querySelector('.rq-viewer-title svg')
const click = (el: Element) => act(async () => (el as HTMLElement).click())
const press = (key: string) => act(async () => void window.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true })))
const open = (label: string) => click(document.querySelector(`.rq-controls [aria-label="Open ${label}"]`)!)
const pickInViewer = (label: string) => click([...viewer().querySelectorAll('.rq-variant-pick')].find((o) => o.textContent!.includes(label))!)

beforeEach(async () => {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  forgetDrafts()
  sent = null
  root = createRoot(document.body.appendChild(document.createElement('div')))
  await act(async () => root.render(<MemoryRouter><DecisionBody r={r} phone={false} deliver={(_, a) => (sent = a)} /></MemoryRouter>))
})
afterEach(async () => {
  await act(async () => root.unmount())
  document.body.innerHTML = ''
})

it('opens, marks and answers the option of the question it is in', async () => {
  await open('Logo 2')
  expect(shown()).toContain('logo-2')
  expect(marked()).toBe(false)

  await pickInViewer('Logo 2')
  expect(marked()).toBe(true)
  await pickInViewer('Page 1')
  expect(marked()).toBe(true)

  // Page 1, Page 2, Logo 1, Logo 2: the picked ones are marked, and only those.
  const marks: [string, boolean][] = [[shown(), marked()]]
  for (let i = 0; i < 3; i++) {
    await press('ArrowLeft')
    marks.push([shown(), marked()])
  }
  expect(marks.map(([src, on]) => [src.match(/(page|logo)-\d/)![0], on])).toEqual([['logo-2', true], ['logo-1', false], ['page-2', false], ['page-1', true]])

  await press('Escape')
  await act(async () => void window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', metaKey: true, bubbles: true })))
  expect(sent?.values).toMatchObject({ page: { option: '1' }, logo: { option: '2' } })
})
