import { useEffect } from 'react'
import { create } from 'zustand'
import { useReplica } from '../replica/store'
import type { Replica } from '../replica/types'
import { useSession } from '../session'
import { remember, stored, useUi } from '../ui/state'
import { allDone, FINISHED, firstIssuePicks, getStartedSteps, HIDDEN, myAgents, showsGetStarted, STEP, type Person, type Step, type StepId } from './getStarted'
import { OWNER } from './roles'
import { useWorkspace, workspaceNow } from './workspaces'

/** The marks written while the app runs, so that the card goes at once; the device keeps them. */
const useMarks = create<{ marks: Record<string, string> }>(() => ({ marks: {} }))

export const markKey = (workspace: string, me: string) => `zk-get-started:${workspace}:${me}`

function setMark(key: string, mark: string) {
  remember(key, mark)
  useMarks.setState((s) => ({ marks: { ...s.marks, [key]: mark } }))
}

const markAt = (key: string) => useMarks.getState().marks[key] ?? stored(key, '')

/** What this device keeps of the steps, for whoever is in the workspace on screen. */
export function useMark(): string {
  const me = useSession((s) => s.member?.id ?? '')
  const key = markKey(useWorkspace()?.id ?? '', me)
  return useMarks((s) => s.marks[key]) ?? stored(key, '')
}

function hereKey(): string | null {
  const workspace = workspaceNow()
  const me = useSession.getState().member?.id
  return workspace && me ? markKey(workspace.id, me) : null
}

export function markNow(): string {
  const key = hereKey()
  return key ? markAt(key) : ''
}

function markSteps(mark: string) {
  const key = hereKey()
  if (key) setMark(key, mark)
}

export const hideSteps = () => markSteps(HIDDEN)
export const finishSteps = () => markSteps(FINISHED)
/** Takes back `hideSteps`. */
export const bringBackSteps = () => markSteps('')

type Workspace = ReturnType<typeof workspaceNow>

export const personIn = (workspace: Workspace, me: string): Person => ({ me, owner: workspace?.role === OWNER })

/** The steps to show, or null when there is nothing to show. */
function shown(r: Replica, person: Person, mark: string, caughtUp: boolean): Step[] | null {
  const steps = getStartedSteps(r, person)
  return showsGetStarted(steps, mark, caughtUp) ? steps : null
}

/** For a caller outside React, such as an open menu. */
export function getStartedNow(): Step[] | null {
  const workspace = workspaceNow()
  const me = useSession.getState().member?.id
  if (!workspace || !me) return null
  const { view, caughtUp } = useReplica.getState()
  const key = markKey(workspace.id, me)
  return shown(view, personIn(workspace, me), markAt(key), caughtUp)
}

export function useGetStarted(): Step[] | null {
  const me = useSession((s) => s.member?.id ?? '')
  const workspace = useWorkspace()
  const view = useReplica((s) => s.view)
  const base = useReplica((s) => s.base)
  const caughtUp = useReplica((s) => s.caughtUp)
  const key = markKey(workspace?.id ?? '', me)
  const written = useMarks((s) => s.marks[key])
  const mark = written ?? stored(key, '')
  const ready = !!workspace && !!me && caughtUp
  // Finished is what the server has confirmed: a write it refuses must not end the card for good.
  const finished = ready && allDone(getStartedSteps(base, personIn(workspace, me)))
  useEffect(() => {
    if (finished && !mark) setMark(key, FINISHED)
  }, [finished, mark, key])
  return ready ? shown(view, personIn(workspace, me), mark, caughtUp) : null
}

export function openStep(id: StepId) {
  const ui = useUi.getState()
  if (id === STEP.connect) return ui.setConnect(true)
  if (id === STEP.project) return ui.setNewProject(true)
  const view = useReplica.getState().view
  const person = personIn(workspaceNow(), useSession.getState().member!.id)
  const picks = firstIssuePicks(view, myAgents(view, person))
  if (picks) ui.openIssueFor(picks)
  else ui.openNewIssue()
}
