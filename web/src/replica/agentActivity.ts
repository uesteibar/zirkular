import { create } from 'zustand'
import { isFinished } from './relations'
import type { Issue } from './types'

/** What an agent does on an issue now, as whatever runs it reports (law 42). */
export type AgentActivity = {
  project_id: string
  issue_key: string
  /** Who reported it: the agent the issue was assigned to. */
  member: string
  state: 'working' | 'queued'
  reason?: string
  since: number
  expires_at: number
}

/** The whole set, as the sync stream last sent it. No event tells of it, so it is no part of the replica and never cached. */
export const useActivities = create<{ all: AgentActivity[] }>(() => ({ all: [] }))

export const receiveActivities = (all: AgentActivity[]) => useActivities.setState({ all })

/** The end of one comes with no message, and a change made here shows before the server knows of it: both count at once. */
export function currentActivity(all: AgentActivity[], i: Issue, now: number): AgentActivity | undefined {
  if (isFinished(i.status)) return undefined
  // Keys repeat between workspaces, and the stream carries them all.
  const of = all.find((a) => a.issue_key === i.key && a.project_id === i.project_id)
  return of && of.member === i.assignee_id && of.expires_at > now ? of : undefined
}
