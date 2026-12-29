import { useLayoutEffect, useRef } from 'react'
import { useLocation } from 'react-router'
import type { Status } from '../../replica/types'
import { isMobile, reducedMotion } from '../../ui/state'
import { path } from '../routes'
import { first, type SetUp } from './rules'
import { useFirstLook } from './useFirstLook'
import type { SetUpNow } from './useSetUp'

const OUTLINE_MS = 1_900
/** A board that opens for the change draws its cards a moment later. */
const DRAWN_WITHIN_MS = 1_000
const OUTLINE = '0 0 0 1.5px var(--ink), 0 8px 20px -8px rgba(24,24,27,.35)'

type Columns = Record<string, Status>

/** The card to show: the first issue, when it changed column, or when the agent has issues for the first time. */
function changed(s: SetUp, before: Columns): string | undefined {
  const top = first(s)
  if (!top) return
  const isNew = before[top.key] ? before[top.key] !== top.status : !Object.keys(before).length
  return isNew ? top.key : undefined
}

function outline(card: HTMLElement) {
  // A phone shows one column, which they chose: it stays.
  if (!isMobile()) card.scrollIntoView({ behavior: reducedMotion() ? 'auto' : 'smooth', inline: 'nearest', block: 'nearest' })
  card.animate([{ boxShadow: OUTLINE }, { boxShadow: OUTLINE, offset: 0.6 }, {}], OUTLINE_MS)
}

function showCard(key: string, isOnBoard: () => boolean, until: number) {
  const card = isOnBoard() && document.querySelector<HTMLElement>(`.kcard[data-key="${key}"]`)
  if (card) outline(card)
  else if (Date.now() < until) requestAnimationFrame(() => showCard(key, isOnBoard, until))
}

/** Shows on the board of the project what just changed there. The app opens it by itself, so they must see why. */
export function useTouch(now: SetUpNow | null) {
  const { pathname } = useLocation()
  const isFirstLook = useFirstLook()
  const seen = useRef<Columns | null>(null)
  const page = useRef(pathname)

  useLayoutEffect(() => {
    page.current = pathname
    const before = seen.current
    seen.current = now && Object.fromEntries(now.s.theirs.map((i) => [i.key, i.status]))
    const isFirst = isFirstLook()
    if (!now || !before || isFirst || now.place === 'hidden' || now.place === 'page' || now.where === 'end') return
    const key = changed(now.s, before)
    const board = now.s.project && path.project(now.s.project.id)
    if (key) showCard(key, () => page.current === board, Date.now() + DRAWN_WITHIN_MS)
  })
}
