import type { AgentRequest } from '../replica/types'

/** Two requests open together on one issue make a group; one stays a plain row. */
export const GROUP_MIN = 2
const GROUP_PREFIX = 'issue:'

export type InboxEntry =
  | { kind: 'one'; id: string; request: AgentRequest }
  | { kind: 'group'; id: string; issue_key: string; requests: AgentRequest[] }

const OLDER_SEPARATOR = '@'
/** The latest group of an issue is `issue:KEY`; an older one adds the id of its first request. */
export const groupId = (issueKey: string, olderFirstId?: string) => GROUP_PREFIX + issueKey + (olderFirstId ? OLDER_SEPARATOR + olderFirstId : '')
export const groupIssueKey = (id: string) => (id.startsWith(GROUP_PREFIX) ? id.slice(GROUP_PREFIX.length).split(OLDER_SEPARATOR)[0]! : null)

const byAsked = (a: AgentRequest, b: AgentRequest) => a.created_at - b.created_at
const answeredAt = (r: AgentRequest) => r.answer?.at ?? 0

/** A pending request is open-ended: it overlaps everything asked after it. */
const endsAt = (r: AgentRequest) => (r.state === 'pending' ? Infinity : answeredAt(r))

/** Requests whose lifetimes (asked until answered) touch one another, directly or through a third. */
function overlapping(rs: AgentRequest[]): AgentRequest[][] {
  const clusters: AgentRequest[][] = []
  let reach = -Infinity
  for (const r of [...rs].sort(byAsked)) {
    if (clusters.length && r.created_at <= reach) clusters[clusters.length - 1]!.push(r)
    else clusters.push([r])
    reach = Math.max(reach, endsAt(r))
  }
  return clusters
}

/**
 * The requests that make one group. With something pending: all the pending requests plus those
 * answered since the oldest of them was asked. With nothing pending: requests that were open at
 * the same time. Derived from the data alone, so a reload does not change the shape of a group.
 */
function clusters(rs: AgentRequest[]): AgentRequest[][] {
  return overlapping(rs).flatMap((c) => {
    const open = c.filter((r) => r.state === 'pending')
    if (!open.length) return [c]
    const since = Math.min(...open.map((r) => r.created_at))
    const kept = c.filter((r) => endsAt(r) >= since)
    return [kept, ...overlapping(c.filter((r) => endsAt(r) < since))]
  })
}

/**
 * The inbox as rows. Requests for me on one issue that were open together form a group. A group
 * with a pending member is a pending row, with every member answered it is one answered row.
 */
export function groupInbox(all: AgentRequest[], me: string): { pending: InboxEntry[]; answered: InboxEntry[] } {
  const byIssue = new Map<string, AgentRequest[]>()
  // A withdrawn request is gone from the inbox: its asker took it back.
  for (const r of all.filter((r) => r.to === me && r.state !== 'withdrawn')) byIssue.set(r.issue_key, [...(byIssue.get(r.issue_key) ?? []), r])

  const pending: InboxEntry[] = []
  const answered: InboxEntry[] = []
  for (const [issue, rs] of byIssue) {
    const found = clusters(rs).sort((a, b) => byAsked(a[0]!, b[0]!))
    for (const [i, members] of found.entries()) {
      const isOpen = members.some((r) => r.state === 'pending')
      const entry: InboxEntry =
        members.length >= GROUP_MIN
          ? { kind: 'group', id: groupId(issue, i < found.length - 1 ? members[0]!.id : undefined), issue_key: issue, requests: members }
          : { kind: 'one', id: members[0]!.id, request: members[0]! }
      ;(isOpen ? pending : answered).push(entry)
    }
  }
  const asked = (e: InboxEntry) => (e.kind === 'one' ? e.request.created_at : e.requests[0]!.created_at)
  return { pending: pending.sort((a, b) => asked(a) - asked(b)), answered: answered.sort((a, b) => entryDoneAt(b) - entryDoneAt(a)) }
}

const DAY_MS = 24 * 60 * 60 * 1000

const entryDoneAt = (e: InboxEntry) => (e.kind === 'one' ? answeredAt(e.request) : Math.max(...e.requests.map(answeredAt)))

/** Splits answered rows, newest first, into those answered less than a day ago and the rest. */
export function splitAnswered(entries: InboxEntry[], now = Date.now()): { recent: InboxEntry[]; older: InboxEntry[] } {
  const recent: InboxEntry[] = []
  const older: InboxEntry[] = []
  for (const e of entries) (now - entryDoneAt(e) < DAY_MS ? recent : older).push(e)
  return { recent, older }
}

/** What the inbox badge counts: rows to answer, an issue group being one. */
export const pendingRowCount = (all: AgentRequest[], me: string) => groupInbox(all, me).pending.length

export const answeredCount = (rs: AgentRequest[]) => rs.filter((r) => r.state === 'answered').length

/** One line for a folded section: what was answered. */
export function answerSummary(r: AgentRequest): string {
  const a = r.answer
  if (!a) return ''
  switch (a.kind) {
    case 'approve':
      return 'Approved'
    case 'reject':
      return 'Rejected'
    case 'choose':
      return a.label ?? r.options[a.index ?? 0]?.label ?? 'Chosen'
    default:
      return a.text?.split('\n')[0] || 'Answered'
  }
}

/** The note that came with an answer, shown after it. Nothing when the answer is the note itself. */
export function answerNote(r: AgentRequest): string {
  const a = r.answer
  if (a?.via === 'elsewhere') return a.where ?? ''
  if (!a || a.kind === 'answer') return ''
  return a.note?.split('\n')[0] ?? ''
}

/** Distinct askers of a group, in the order they first asked. */
export const askers = (rs: AgentRequest[]): string[] => [...new Set(rs.map((r) => r.from))]
