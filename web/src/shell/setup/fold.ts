import { flushSync } from 'react-dom'
import { reducedMotion } from '../../ui/state'
import { keep } from './device'

const EASE = 'cubic-bezier(.22,1,.36,1)'
const SHRINK_MS = 680
const GLIDE_MS = 800
const FADE_MS = 220
const CARD_IN_MS = 200
const CARD_RADIUS_PX = 10

/** What the panel moves when it comes or goes (setup.css). */
const MOVED = ['.app', '.bar-lead']
const MOVED_PROPS = ['marginLeft', 'marginTop', 'width', 'height', 'minWidth', 'borderRadius', 'gridTemplateColumns'] as const

const drawn = (el: HTMLElement) => el.getClientRects().length > 0
const find = (...selectors: string[]) => selectors.map((s) => document.querySelector<HTMLElement>(s)).find((el) => el && drawn(el)) ?? null

/** The card, or the one button of the folded sidebar. */
const card = () => find('.gs-card', '.gs-rail')

const looks = (el: HTMLElement): Keyframe => {
  const now = getComputedStyle(el)
  return Object.fromEntries(MOVED_PROPS.map((p) => [p, now[p]]))
}

/** Puts `el` where it ends up at once, and hands back the glide to there from where it was. */
function jump(el: HTMLElement, from: Keyframe) {
  el.style.transition = 'none'
  const to = looks(el)
  return () => {
    el.animate([from, to], { duration: GLIDE_MS, easing: EASE })
    void el.offsetWidth
    el.style.transition = ''
  }
}

/** What shrinks: a sheet with the panel's face on it, over everything. */
function makePaper(panel: HTMLElement) {
  const paper = document.createElement('div')
  paper.className = 'su-paper'
  paper.inert = true
  paper.setAttribute('aria-hidden', 'true')
  const face = panel.cloneNode(true) as HTMLElement
  face.style.width = `${panel.offsetWidth}px`
  paper.append(face)
  return paper
}

const box = ({ left, top, width, height }: DOMRect, radius: number): Keyframe => ({ left: `${left}px`, top: `${top}px`, width: `${width}px`, height: `${height}px`, borderRadius: `${radius}px` })

function shrink(paper: HTMLElement, from: DOMRect, to: HTMLElement) {
  document.body.append(paper)
  const waiting = to.animate([{ opacity: 0 }, { opacity: 0 }], { duration: SHRINK_MS, fill: 'forwards' })
  paper.firstElementChild!.animate([{ opacity: 1 }, { opacity: 0 }], { duration: FADE_MS, fill: 'forwards' })
  paper.animate([box(from, 0), box(to.getBoundingClientRect(), CARD_RADIUS_PX)], { duration: SHRINK_MS, easing: EASE, fill: 'forwards' }).onfinish = () => {
    waiting.cancel()
    to.animate([{ opacity: 0 }, { opacity: 1 }], CARD_IN_MS)
    paper.animate([{ opacity: 1 }, { opacity: 0 }], { duration: FADE_MS, fill: 'forwards' }).onfinish = () => paper.remove()
  }
}

/** Moves the focus to what there is to do in the card. */
function focusCard() {
  const to = find('.gs-card button.gs-step.next', '.gs-card .su-copy', '.gs-card h2', '.gs-rail')
  to?.focus({ preventScroll: true })
}

/** The panel becomes the card: one piece of paper that shrinks to where the card is. */
export function foldPanel() {
  const panel = document.querySelector<HTMLElement>('.su-panel')
  const at = document.activeElement
  const wasIn = !at || at === document.body || !!panel?.contains(at)
  const paper = panel && !reducedMotion() ? makePaper(panel) : null
  const from = panel?.getBoundingClientRect()
  const moved = paper ? MOVED.flatMap((s) => document.querySelector<HTMLElement>(s) ?? []).map((el) => ({ el, was: looks(el) })) : []
  flushSync(() => keep({ folded: true }))
  // The card is measured where it comes to rest, so what carries it goes there first.
  const glides = moved.map(({ el, was }) => jump(el, was))
  const to = card()
  if (paper && from && to) shrink(paper, from, to)
  for (const glide of glides) glide()
  if (wasIn) focusCard()
}

/** The control that brings the steps back is in the menu of this button. */
export const focusWorkspaceButton = () => (find('.ws-btn') ?? document.getElementById('main'))?.focus({ preventScroll: true })
