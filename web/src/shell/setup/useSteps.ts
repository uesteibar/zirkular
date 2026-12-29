import { useEffect, useLayoutEffect, useRef } from 'react'
import { useLocation } from 'react-router'
import { showHistory, useReplica } from '../../replica/store'
import { useSession } from '../../session'
import { inField, layerOpen } from '../../ui/layers'
import { isMobile, useUi } from '../../ui/state'
import { issuesPageAt, path } from '../routes'
import { openBoard, showDoneColumn, showPage } from './actions'
import { keep, keptAt, keptKey, useKept } from './device'
import { foldPanel } from './fold'
import { first, isTimed, step, type At, type SetUp } from './rules'
import { useTouch } from './touch'
import { useFirstLook } from './useFirstLook'
import { useClock, type SetUpNow } from './useSetUp'

const SECOND_MS = 1_000
/** Beside the panel the app has no room for a wide sidebar in a window narrower than this. */
const ROOM_FOR_ALL_PX = 1100

/** What the steps do by themselves while they are on. Mounted once, in the shell. */
export function useSteps(now: SetUpNow | null) {
  useBegin(now)
  useTime(now)
  useWhoActed(now)
  useNarrowSidebar(now?.place === 'panel')
  useMoves(now)
  // After the moves: a board that opens for the same answer changes the address first, so the end waits for its drawing.
  useEnd(now)
  useTouch(now)
}

/** From their first look on, the steps are theirs on this device: also once the workspace is not empty any more. */
function useBegin(now: SetUpNow | null) {
  const kept = useKept()
  const begins = !!now && now.place !== 'hidden' && !kept
  const hasOldCode = !!now?.s.agent && !!kept?.code
  useEffect(() => {
    if (begins) keep({})
    if (hasOldCode) keep({ code: undefined, until: undefined, copiedAt: undefined })
  }, [begins, hasOldCode])
}

/** Runs the clock while what a step says depends on the time. */
function useTime(now: SetUpNow | null) {
  const runs = !!now && isTimed(now.s, now.where)
  useEffect(() => {
    if (!runs) return
    const tick = () => useClock.setState({ now: Date.now() })
    tick()
    const timer = setInterval(tick, SECOND_MS)
    return () => clearInterval(timer)
  }, [runs])
}

/** The issue that was started nobody here knows how. */
const startedUnknown = (s: SetUp) => (s.claimedAs === undefined ? s.theirs.find((i) => i.status !== 'backlog' && i.status !== 'todo')?.key : undefined)

/** What came with the snapshot does not say who did it. Two issues matter: the one of the last answer, and the first to be started, also for when it went to Todo. */
function useWhoActed(now: SetUpNow | null) {
  const asked = now?.s.unheard?.issue_key
  const started = now?.where === 'todo' ? first(now.s)?.key : now && startedUnknown(now.s)
  useEffect(() => (asked ? showHistory(asked) : undefined), [asked])
  useEffect(() => (started ? showHistory(started) : undefined), [started])
}

function useNarrowSidebar(beside: boolean) {
  useLayoutEffect(() => {
    const { sideRail, sideWidth, setSide } = useUi.getState()
    if (!beside || sideRail || window.innerWidth >= ROOM_FOR_ALL_PX) return
    setSide({ rail: true, width: sideWidth }, false)
    return () => useUi.getState().setSide({ rail: false, width: useUi.getState().sideWidth }, false)
  }, [beside])
}

const nothingAsked = (me: string) => !Object.values(useReplica.getState().view.requests).some((r) => r.to === me && r.state === 'pending')

/**
 * Whether the board may take the place of what is on the screen: an Inbox with nothing open, now or once the receipt of the
 * answer goes. A phone stays on the page of the answered question, so there that page is such an Inbox too.
 */
function turnFor(pathname: string, s: SetUp, me: string): 'now' | 'later' | 'never' {
  const onAnswered = pathname === path.decisions(s.last?.id)
  if (pathname !== path.decisions() && !onAnswered) return 'never'
  // A phone leaves the answered question once its Undo is gone.
  const isDone = (!onAnswered || (isMobile() && !s.held)) && nothingAsked(me) && !layerOpen()
  return isDone ? 'now' : 'later'
}

/** On the first look the steps just are in the card. The fold draws that card at once to measure it, so not inside an effect. */
function foldAfter(isFirstLook: boolean) {
  if (isFirstLook) keep({ folded: true })
  else queueMicrotask(() => keptAt(keptKey())?.folded || foldPanel())
}

/** The two moves of the app (`step`). They never take away what the person reads. */
function useMoves(now: SetUpNow | null) {
  const { pathname } = useLocation()
  const isFirstLook = useFirstLook()
  const me = useSession((s) => s.member?.id ?? '')
  const last = useRef<string | null>(null)
  const toBoard = useRef(false)

  useLayoutEffect(() => {
    if (!now) return
    const isFirst = isFirstLook()
    const does = step(now.s, { last: isFirst ? null : last.current, folded: now.place !== 'picture' && now.place !== 'panel' })
    last.current = does.seen
    if (does.fold) foldAfter(isFirst)
    // Never while they read the page of a phone.
    const turn = now.place !== 'page' && (does.board || toBoard.current) ? turnFor(pathname, now.s, me) : 'never'
    toBoard.current = turn === 'later'
    if (turn === 'now') openBoard(now.s)
  })
}

/** A project's board, another tab's list, or an Inbox with nothing open: the page can come over it. */
function isList(pathname: string, answered: string | undefined, me: string) {
  if (pathname === path.decisions() || pathname === path.decisions(answered)) return nothingAsked(me)
  return !!issuesPageAt(pathname) || [path.inbox(), path.pulse, path.my, path.projects].includes(pathname)
}

/** The router draws a page a moment after the address says that they are on their way to it. */
const isThere = (pathname: string) => window.location.pathname === pathname

/** Nothing is read or written. An answer that can still be undone is still being written. */
const isFree = (pathname: string, s: SetUp, me: string) =>
  isThere(pathname) && isList(pathname, s.last?.id, me) && !s.held && !layerOpen() && !inField()

/** A computer says the end in its card. A phone that shows the page says it already. */
const endWaits = (now: SetUpNow, before: At | null, waited: boolean) =>
  now.place === 'shut' && now.where === 'end' && (waited || (before !== null && before !== 'end'))

/** The steps were in the middle and are at their end now, with the app open. The first look is never such a turn. */
const turnsToEnd = (now: SetUpNow, before: At | null) => before !== null && before !== 'end' && now.where === 'end'

/** On a phone the end shows by itself, once: reached with the app open, at the first moment that takes nothing from them. */
function useEnd(now: SetUpNow | null) {
  const { pathname } = useLocation()
  const isFirstLook = useFirstLook()
  const me = useSession((s) => s.member?.id ?? '')
  const before = useRef<At | null>(null)
  const waits = useRef(false)
  useLayoutEffect(() => {
    if (!now) return
    const isFirst = isFirstLook()
    if (turnsToEnd(now, before.current)) showDoneColumn(now.s)
    waits.current = endWaits(now, before.current, waits.current)
    before.current = isFirst ? null : now.where
    if (!waits.current) return
    const open = () => {
      if (!waits.current || !isFree(pathname, now.s, me)) return
      waits.current = false
      showPage()
    }
    open()
    // A menu that closes and a field that is left do not render this again.
    const again = setInterval(open, SECOND_MS)
    return () => clearInterval(again)
  })
}
