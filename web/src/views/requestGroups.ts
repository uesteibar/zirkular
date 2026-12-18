import type { AgentRequest } from '../replica/types'

/** Two pending requests on one issue make a group; one stays a plain row. */
export const GROUP_MIN = 2
const GROUP_PREFIX = 'issue:'

export type InboxEntry =
  | { kind: 'one'; id: string; request: AgentRequest }
  | { kind: 'group'; id: string; issue_key: string; requests: AgentRequest[] }

export const groupId = (issueKey: string) => GROUP_PREFIX + issueKey
export const groupIssueKey = (id: string) => (id.startsWith(GROUP_PREFIX) ? id.slice(GROUP_PREFIX.length) : null)

const byAsked = (a: AgentRequest, b: AgentRequest) => a.created_at - b.created_at
const answeredAt = (r: AgentRequest) => r.answer?.at ?? 0

/**
 * The inbox as rows. Pending requests for me on one issue form a group when there are
 * two or more. `remembered` holds the ids of requests that were seen in a group: they
 * stay in it once answered, so the form does not fall apart while it is being filled in.
 * A group whose members are all answered moves to `answered` as one row.
 */
export function groupInbox(all: AgentRequest[], me: string, remembered: ReadonlySet<string>): { pending: InboxEntry[]; answered: InboxEntry[] } {
  const mine = all.filter((r) => r.to === me)
  const byIssue = new Map<string, AgentRequest[]>()
  for (const r of mine) byIssue.set(r.issue_key, [...(byIssue.get(r.issue_key) ?? []), r])

  const pending: InboxEntry[] = []
  const answered: InboxEntry[] = []
  for (const [issue, rs] of byIssue) {
    const open = rs.filter((r) => r.state === 'pending')
    const batched = rs.filter((r) => remembered.has(r.id) || (r.state === 'pending' && open.length >= GROUP_MIN))
    const grouped = new Set(batched.map((r) => r.id))
    const group = batched.length >= GROUP_MIN ? batched.sort(byAsked) : []
    if (group.length) {
      const entry: InboxEntry = { kind: 'group', id: groupId(issue), issue_key: issue, requests: group }
      ;(group.some((r) => r.state === 'pending') ? pending : answered).push(entry)
    }
    for (const r of rs) {
      if (group.length && grouped.has(r.id)) continue
      const entry: InboxEntry = { kind: 'one', id: r.id, request: r }
      ;(r.state === 'pending' ? pending : answered).push(entry)
    }
  }
  const asked = (e: InboxEntry) => (e.kind === 'one' ? e.request.created_at : e.requests[0]!.created_at)
  const done = (e: InboxEntry) => (e.kind === 'one' ? answeredAt(e.request) : Math.max(...e.requests.map(answeredAt)))
  return { pending: pending.sort((a, b) => asked(a) - asked(b)), answered: answered.sort((a, b) => done(a) - done(b)) }
}

/** What a group row quotes on its third line: the first title, and how many more. */
export function previewTitles(rs: AgentRequest[]): { title: string; more: number } {
  return { title: rs[0]?.title ?? '', more: Math.max(0, rs.length - 1) }
}

/** Requests seen as part of a group stay in it for the session, so a form does not fall apart as it is answered. */
export const remembered = new Set<string>()

/** What the inbox badge counts: rows to answer, an issue group being one. */
export const pendingRowCount = (all: AgentRequest[], me: string) => groupInbox(all, me, remembered).pending.length

export const answeredCount = (rs: AgentRequest[]) => rs.filter((r) => r.state === 'answered').length

/** The ids a group row stands for, to remember. */
export const groupMemberIds = (entries: InboxEntry[]): string[] =>
  entries.flatMap((e) => (e.kind === 'group' ? e.requests.map((r) => r.id) : []))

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

/** The note that came with an approval, a rejection or a choice. */
export const answerNote = (r: AgentRequest): string => (r.answer?.kind === 'answer' ? '' : (r.answer?.note ?? ''))

/** Distinct askers of a group, in the order they first asked. */
export const askers = (rs: AgentRequest[]): string[] => [...new Set(rs.map((r) => r.from))]
