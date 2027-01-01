import { currentActivity, type AgentActivity } from '../replica/agentActivity'
import { activeClaim } from '../replica/claims'
import type { Claim, Issue, Member } from '../replica/types'
import { rel } from '../ui/time'

/** What the assignee avatar of a card or row shows besides who it is. */
export type AssigneeState = {
  /** Someone holds the issue: a ring. */
  claimed: boolean
  /** A turn of the agent runs, or work waits for a free slot: a badge. */
  activity: AgentActivity['state'] | null
  /** All of it in words, or null when there is neither ring nor badge. */
  words: string | null
}

const SOMEONE = 'someone'
const DOING = { working: (age: string) => (age === 'now' ? 'working now' : `working for ${age}`), queued: (age: string) => `queued ${age}` }

/** `reported` is what the agent was last heard to do; one that has run out or lost its ground counts for nothing. */
export function assigneeState(issue: Issue, reported: AgentActivity | undefined, members: Record<string, Member>, now: number): AssigneeState {
  const claim = activeClaim(issue, now)
  const activity = currentActivity(reported ? [reported] : [], issue, now)
  return { claimed: !!claim, activity: activity?.state ?? null, words: claim || activity ? words(issue, claim, activity, members, now) : null }
}

function words(issue: Issue, claim: Claim | null, activity: AgentActivity | undefined, members: Record<string, Member>, now: number): string {
  const assignee = issue.assignee_id ? members[issue.assignee_id] : undefined
  const doing = activity ? [DOING[activity.state](rel(activity.since, now)), activity.reason] : []
  return [assignee?.short, ...doing, ...claimWords(issue, claim, members)].filter(Boolean).join(' · ')
}

/** `claimed · zk-auto`; the holder is named when it is not the assignee. */
function claimWords(issue: Issue, claim: Claim | null, members: Record<string, Member>): (string | null)[] {
  if (!claim) return ['not claimed']
  if (claim.member === issue.assignee_id) return ['claimed', claim.label]
  const claimedBy = issue.assignee_id ? 'claimed by' : 'Claimed by'
  return [`${claimedBy} ${members[claim.member]?.short ?? SOMEONE}`, claim.label]
}
