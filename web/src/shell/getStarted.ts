/**
 * The rules of "Get started": the three steps from a new account to an agent with work, and whether to show them.
 * Pure, so that the Android app can follow it line by line.
 */
import { allowedAgents, isOpenToAllAgents } from '../replica/agentAccess'
import { isPersonal } from '../replica/personal'
import { activeMembers, sortedProjects } from '../replica/select'
import type { Member, Project, Replica } from '../replica/types'

export const STEP = { connect: 'connect', project: 'project', issue: 'issue' } as const
export type StepId = (typeof STEP)[keyof typeof STEP]
export type Step = { id: StepId; done: boolean }

/** Who the steps are for, and whether they own this workspace. */
export type Person = { me: string; owner: boolean }

export const GET_STARTED = 'Get started'
export const HIDE_STEPS = 'Hide these steps'

/** What is kept on this device, per person and workspace: none of these is the first visit. */
export const HIDDEN = 'hidden'
export const FINISHED = 'finished'

/** The agents I connected; an owner also answers for those nobody is known to have connected. */
export const myAgents = (r: Replica, { me, owner }: Person): Member[] =>
  activeMembers(r, 'agent').filter((a) => (a.connected_by ? a.connected_by === me : owner))

const sharedProjects = (r: Replica) => sortedProjects(r).filter((p) => !isPersonal(p))
const canUse = (r: Replica, project: Project, agent: Member) => allowedAgents(r, project).some((a) => a.id === agent.id)

export function getStartedSteps(r: Replica, person: Person): Step[] {
  const mine = myAgents(r, person)
  const ids = new Set(mine.map((a) => a.id))
  // With no agent of mine yet, a shared project open to all is one the next agent can use.
  const serves = (p: Project) => (mine.length ? mine.some((a) => canUse(r, p, a)) : isOpenToAllAgents(p))
  return [
    { id: STEP.connect, done: mine.length > 0 },
    { id: STEP.project, done: sharedProjects(r).some(serves) },
    { id: STEP.issue, done: Object.values(r.issues).some((i) => !!i.assignee_id && ids.has(i.assignee_id)) },
  ]
}

/** The first open step, the one to do now. */
export const nextStep = (steps: Step[]): StepId | undefined => steps.find((s) => !s.done)?.id

export const allDone = (steps: Step[]) => !nextStep(steps)

/** `mark` is what the device keeps. Until the replica is caught up a step may look open that is not. */
export const showsGetStarted = (steps: Step[], mark: string, caughtUp: boolean) =>
  caughtUp && mark !== HIDDEN && mark !== FINISHED && !allDone(steps)

/** The assignee and project a first issue opens with: a shared project before a personal one. */
export function firstIssuePicks(r: Replica, agents: Member[]): { assignee: string; project: string } | null {
  const projects = [...sharedProjects(r), ...sortedProjects(r).filter(isPersonal)]
  for (const project of projects) {
    const agent = agents.find((a) => canUse(r, project, a))
    if (agent) return { assignee: agent.id, project: project.id }
  }
  return null
}

/** The step the connect sheet offers once `agent` has joined: a project it can use comes before its first issue. */
export function joinedOffer(r: Replica, person: Person, agent: Member): typeof STEP.project | typeof STEP.issue | null {
  if (allDone(getStartedSteps(r, person))) return null
  return sharedProjects(r).some((p) => canUse(r, p, agent)) ? STEP.issue : STEP.project
}
