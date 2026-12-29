import { useMemo } from 'react'
import { create } from 'zustand'
import { told, useReplica } from '../../replica/store'
import type { Replica } from '../../replica/types'
import { useSession } from '../../session'
import { isMobile, usePhone } from '../../ui/state'
import { HIDDEN } from '../getStarted'
import { markNow, personIn, useMark } from '../useGetStarted'
import { useWorkspace, workspaceNow } from '../workspaces'
import { keptAt, keptKey, useKept, type Kept } from './device'
import { at, isSetUp, read, type At, type SetUp } from './rules'

/**
 * Where the steps show. `picture`: the panel, with the app behind it as a picture until an agent is in. A phone has a page
 * of its own instead: open, or `shut` with its row in More.
 */
export type Place = 'picture' | 'panel' | 'card' | 'hidden' | 'page' | 'shut'
export type SetUpNow = { s: SetUp; where: At; place: Place }

/** The time the steps go by. It runs only while a step waits for it (`useSteps`). */
export const useClock = create<{ now: number }>(() => ({ now: Date.now() }))

/** The answer that is on the screen and that the server does not have for good. */
const heldAnswer = (view: Replica, server: Replica) =>
  Object.values(view.requests).find((r) => r.state === 'answered' && server.requests[r.id]?.state === 'pending')?.id

function placeOf(s: SetUp, folded: boolean, mark: string): Place {
  if (mark === HIDDEN) return 'hidden'
  if (folded) return 'card'
  return s.agent ? 'panel' : 'picture'
}

/** A phone has no Hide: whatever was folded or hidden on a computer only keeps the page from opening by itself. */
const onPhone = (kept: Kept | null, mark: string): Place => ((kept?.shut ?? (!!kept?.folded || mark === HIDDEN)) ? 'shut' : 'page')

export const isOnPhone = (now: SetUpNow | null) => now?.place === 'page' || now?.place === 'shut'
export const usePageOpen = () => useSetUp()?.place === 'page'

type Seen = Pick<ReturnType<typeof useReplica.getState>, 'view' | 'base' | 'held' | 'phase' | 'caughtUp' | 'fresh'> & {
  phone: boolean
  me: string
  workspace: ReturnType<typeof workspaceNow>
  kept: Kept | null
  mark: string
  now: number
}

function look({ view, base, held, phase, caughtUp, fresh, phone, me, workspace, kept, mark, now }: Seen): SetUpNow | null {
  // Until the server was heard, a workspace may look empty that is not.
  const sure = !!kept || caughtUp || fresh
  if (!me || !workspace || phase !== 'ready' || !sure || kept?.over) return null
  if (!isSetUp(view, { ...personIn(workspace, me), began: !!kept, mark })) return null
  const s = read(view, { me, way: kept?.way ?? null, now, address: window.location.origin, held: heldAnswer(view, told({ base, held })) })
  return { s, where: at(s), place: phone ? onPhone(kept, mark) : placeOf(s, !!kept?.folded, mark) }
}

/** The first steps for the person on this screen, or null when they are not for them: then today's card is. */
export function useSetUp(): SetUpNow | null {
  const phone = usePhone()
  const me = useSession((s) => s.member?.id ?? '')
  const workspace = useWorkspace()
  const replica = useReplica()
  const kept = useKept()
  const mark = useMark()
  const now = useClock((s) => s.now)
  return useMemo(() => look({ ...replica, phone, me, workspace, kept, mark, now }), [replica, phone, me, workspace, kept, mark, now])
}

/** Whether the app is only a picture behind the panel. */
export const useIsPicture = () => useSetUp()?.place === 'picture'

/** For a caller outside React, such as an open menu. */
export function setUpNow(): SetUpNow | null {
  if (useReplica.getState().phase !== 'ready') return null
  const { now } = useClock.getState()
  const me = useSession.getState().member?.id ?? ''
  return look({ ...useReplica.getState(), phone: isMobile(), me, workspace: workspaceNow(), kept: keptAt(keptKey()), mark: markNow(), now })
}

/** Whether they hid the steps with something still to do. */
export function hasHiddenSteps(): boolean {
  const steps = setUpNow()
  return steps?.place === 'hidden' && steps.where !== 'end'
}
