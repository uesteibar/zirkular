import type { AgentsBody } from '../api'
import { isPersonal } from './personal'
import { activeMembers } from './select'
import type { AgentAccess, Member, Project, Replica } from './types'

export const ALL_AGENTS: AgentAccess = 'all'
export const SELECTED_AGENTS: AgentAccess = 'selected'
/** The first row of the Allowed agents picker. No member has this id. */
export const ALL_AGENTS_ROW = 'all-agents'
/** Up to this many issue keys are named in a toast; past it they are counted. */
const MAX_NAMED_KEYS = 2

/** A shared project starts open to every agent and a personal one to none. */
export const agentAccess = (project: Project): AgentAccess => project.agent_access ?? (isPersonal(project) ? SELECTED_AGENTS : ALL_AGENTS)

export const isOpenToAllAgents = (project: Project) => agentAccess(project) === ALL_AGENTS

/** The agents a restricted project lists that are still members, in the order they came. */
export const listedAgents = (r: Replica, project: Project): Member[] =>
  (project.agents ?? []).map((id) => r.members[id]).filter((m): m is Member => !!m && !m.revoked_at)

/** The agents that can use a project now. */
export const allowedAgents = (r: Replica, project: Project): Member[] =>
  isOpenToAllAgents(project) ? activeMembers(r, 'agent') : listedAgents(r, project)

/**
 * Who an issue of this project can go to: every human of a shared project (the owner of a personal one) and the
 * agents that can use it. `null` means everyone.
 */
export function assignablePeople(r: Replica, projectId: string): Member[] | null {
  const project = r.projects[projectId]
  if (!project) return null
  if (isPersonal(project)) {
    const owner = r.members[project.owner_id]
    return [...(owner && !owner.revoked_at ? [owner] : []), ...allowedAgents(r, project)]
  }
  if (isOpenToAllAgents(project)) return null
  return [...activeMembers(r, 'human'), ...listedAgents(r, project)]
}

/** What the picker shows ticked: in an open project, All agents and every agent with it. */
export const pickerSelection = (r: Replica, project: Project): string[] =>
  isOpenToAllAgents(project) ? [ALL_AGENTS_ROW, ...activeMembers(r, 'agent').map((m) => m.id)] : (project.agents ?? [])

/** One pick in the picker: the request, the request that takes it back, and who can use the project after it. */
export type AgentPick = { body: AgentsBody; undo: AgentsBody; access: AgentAccess; agents: string[]; lost: Member[]; gained: Member[] }

export function planAgentPick(r: Replica, project: Project, pick: string): AgentPick {
  const before = allowedAgents(r, project)
  const listed = listedAgents(r, project).map((m) => m.id)
  const every = activeMembers(r, 'agent').map((m) => m.id)
  const open = isOpenToAllAgents(project)
  const restoreList: AgentsBody = { agent_access: SELECTED_AGENTS, agents: listed }
  const reopen: AgentsBody = { agent_access: ALL_AGENTS }
  const plan = (body: AgentsBody, undo: AgentsBody, access: AgentAccess, agents: string[]) => {
    const after = access === ALL_AGENTS ? every : agents
    const lost = before.filter((m) => !after.includes(m.id))
    const gained = after.filter((id) => !before.some((m) => m.id === id)).map((id) => r.members[id]!)
    return { body, undo, access, agents: access === ALL_AGENTS ? [] : agents, lost, gained }
  }
  if (pick === ALL_AGENTS_ROW) {
    // Unticking All agents takes nobody out: only the agents that join later stay out.
    return open
      ? plan({ agent_access: SELECTED_AGENTS, agents: every }, reopen, SELECTED_AGENTS, every)
      : plan(reopen, restoreList, ALL_AGENTS, [])
  }
  // The server keeps every other agent in, the ones that joined a moment ago included.
  if (open) return plan({ remove: [pick] }, reopen, SELECTED_AGENTS, every.filter((id) => id !== pick))
  if (listed.includes(pick)) return plan({ remove: [pick] }, { invite: [pick] }, SELECTED_AGENTS, listed.filter((id) => id !== pick))
  return plan({ invite: [pick] }, { remove: [pick] }, SELECTED_AGENTS, [...listed, pick])
}

/** Why the server withdraws the questions of someone who can no longer see their project. */
export const ASKER_GONE = 'who asked can no longer see the project'

/** What an agent taken out of a project loses there: the issues assigned to it, the claims it holds on others and the questions it has pending. */
export function lostWork(r: Replica, projectId: string, agentId: string) {
  const issues = Object.values(r.issues)
    .filter((i) => i.project_id === projectId)
    .sort((a, b) => a.number - b.number || a.key.localeCompare(b.key))
  return {
    unassigned: issues.filter((i) => i.assignee_id === agentId).map((i) => i.key),
    released: issues.filter((i) => i.assignee_id !== agentId && i.claim?.member === agentId).map((i) => i.key),
    withdrawn: Object.values(r.requests).filter((q) => q.state === 'pending' && q.from === agentId && r.issues[q.issue_key]?.project_id === projectId),
  }
}

const named = (keys: string[]) =>
  keys.length > MAX_NAMED_KEYS ? `${keys.length} issues` : keys.join(' and ')

/** The toast after a pick. What an agent lost is said, and nothing promises it back: Undo lets the agent in again, no more. */
export function agentPickMessage(r: Replica, project: Project, pick: AgentPick): string {
  const [lost] = pick.lost
  if (lost) {
    const work = lostWork(r, project.id, lost.id)
    const parts = [
      ...(work.unassigned.length ? [`${named(work.unassigned)} unassigned`] : []),
      ...(work.released.length ? [`${named(work.released)} released`] : []),
      ...(work.withdrawn.length ? [`${work.withdrawn.length} ${work.withdrawn.length === 1 ? 'question' : 'questions'} withdrawn`] : []),
    ]
    return `${lost.short} can no longer use ${project.name}${parts.length ? `. ${parts.join(', ')}` : ''}`
  }
  if (pick.access === ALL_AGENTS) return `Every agent can use ${project.name}`
  const [gained] = pick.gained
  if (gained) return `${gained.short} can use ${project.name}`
  return `New agents will not see ${project.name}`
}
