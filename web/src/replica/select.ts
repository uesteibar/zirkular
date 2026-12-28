import type { AgentRequest, Complexity, Issue, Member, Replica, Status, View } from './types'

export const STATUS_LABEL: Record<Status, string> = {
  in_review: 'In review',
  in_progress: 'In progress',
  waiting: 'Waiting',
  todo: 'Todo',
  backlog: 'Backlog',
  done: 'Done',
  canceled: 'Canceled',
}

/** The order of the list view and of the status menu. */
export const LIST_ORDER: Status[] = ['in_review', 'waiting', 'in_progress', 'todo', 'backlog', 'done', 'canceled']
/** The order the status menu offers. */
export const COMPLEXITY_LABEL: Record<Complexity, string> = { trivial: 'Trivial', mid: 'Mid', deep: 'Deep' }

/** What each value means, in words that do not assume code: the note in the picker. */
export const COMPLEXITY_MEANING: Record<Complexity, string> = {
  trivial: 'Clear and mechanical',
  mid: 'Needs some judgement',
  deep: 'Ambiguous or high stakes',
}

export const COMPLEXITIES: Complexity[] = ['trivial', 'mid', 'deep']

export const STATUS_FLOW: Status[] = ['backlog', 'todo', 'in_progress', 'waiting', 'in_review', 'done', 'canceled']

const DONE_RECENT_MS = 24 * 60 * 60 * 1000

export const byRank = (a: Issue, b: Issue) => (a.rank < b.rank ? -1 : a.rank > b.rank ? 1 : 0)

export const activeMembers = (r: Replica, kind: Member['kind']) =>
  Object.values(r.members)
    .filter((m) => m.kind === kind && !m.revoked_at)
    .sort((a, b) => a.created_at - b.created_at)

export const issuesOf = (r: Replica) => Object.values(r.issues)

export const projectIssues = (r: Replica, projectId: string, epicId?: string) =>
  issuesOf(r).filter((i) => i.project_id === projectId && (!epicId || i.epic_id === epicId))

const inProject = (r: Replica, projectId: string) =>
  Object.values(r.epics)
    .filter((e) => e.project_id === projectId)
    .sort((a, b) => a.created_at - b.created_at)

/** The epics people can pick, filter by and see in lists: the ones not archived. */
export const projectEpics = (r: Replica, projectId: string) => inProject(r, projectId).filter((e) => !e.archived)

/** The epics of a project, archived or not. */
export const everyEpic = inProject

/** The archived epics of a project, in the order they were made. */
export const archivedEpics = (r: Replica, projectId: string) => inProject(r, projectId).filter((e) => e.archived)

const byViewRank = (a: View, b: View) => (a.rank < b.rank ? -1 : a.rank > b.rank ? 1 : 0)

/** The saved views of a project, in the order of its pills. */
export const projectViews = (r: Replica, projectId: string) =>
  Object.values(r.views)
    .filter((v) => v.project_id === projectId)
    .sort(byViewRank)

/** The recurrences anyone may see: those of a deleted project stay in the replica until it comes back or a snapshot. */
export const visibleRecurrences = (r: Replica) => Object.values(r.recurrences).filter((x) => !!r.projects[x.project_id])

/** A project's recurrences, newest first, as the server lists them. */
export const projectRecurrences = (r: Replica, projectId: string) =>
  r.projects[projectId] ? Object.values(r.recurrences).filter((x) => x.project_id === projectId).sort((a, b) => b.created_at - a.created_at) : []

const FINISHED: Status[] = ['done', 'canceled']

/** How far along an epic is: finished issues, out of all of them. */
export function epicProgress(issues: Issue[]) {
  const done = issues.filter((i) => FINISHED.includes(i.status)).length
  return { done, total: issues.length, share: issues.length ? done / issues.length : 0 }
}

export const sortedProjects = (r: Replica) => Object.values(r.projects).sort((a, b) => a.created_at - b.created_at)

/** Requests a human has to answer, oldest first. */
export const pendingFor = (r: Replica, memberId: string): AgentRequest[] =>
  Object.values(r.requests)
    .filter((x) => x.to === memberId && x.state === 'pending')
    .sort((a, b) => a.created_at - b.created_at)

export const answeredFor = (r: Replica, memberId: string): AgentRequest[] =>
  Object.values(r.requests)
    .filter((x) => x.to === memberId && x.state === 'answered')
    .sort((a, b) => (a.answer?.at ?? 0) - (b.answer?.at ?? 0))

export const pendingOnIssue = (r: Replica, key: string) =>
  Object.values(r.requests).filter((x) => x.issue_key === key && x.state === 'pending')

/** Who an issue is waiting on: me when any pending request is for me, else the one who has waited longest. */
export function waitingOn(r: Replica, key: string, me: string): { mine: boolean; who: string } | null {
  const pending = pendingOnIssue(r, key).sort((a, b) => a.created_at - b.created_at)
  if (!pending.length) return null
  const mine = pending.some((x) => x.to === me)
  return { mine, who: mine ? me : pending[0]!.to }
}

/** Pausing tells agents to stop, so it is offered where an agent has the issue, and always while one is paused. */
export function pauseOffered(r: Replica, key: string): boolean {
  const issue = r.issues[key]
  if (!issue) return false
  if (issue.paused_by) return true
  return !!issue.assignee_id && r.members[issue.assignee_id]?.kind === 'agent'
}

export const openCount = (r: Replica, memberId: string) =>
  issuesOf(r).filter((i) => i.assignee_id === memberId && i.status !== 'done' && i.status !== 'canceled').length

export const doneRecent = (issues: Issue[], now: number) =>
  issues.filter((i) => i.status === 'done' && now - i.updated_at < DONE_RECENT_MS).length

export const issueNumberKey = (key: string) => Number(key.split('-')[1])
