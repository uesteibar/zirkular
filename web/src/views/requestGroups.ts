import type { AgentRequest } from '../replica/types'
import { noteOfAnswer, plainAnswer, summarize } from './decision/draft'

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

/** The newest ask in a row: the time a group shows, and what the pending rows are ordered by. */
const newestAsk = (e: InboxEntry) => (e.kind === 'one' ? e.request.created_at : Math.max(...e.requests.map((r) => r.created_at)))
/** A tie in the order is broken by id, so the web and Android apps order the rows alike. */
const byId = (a: InboxEntry, b: InboxEntry) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0)

/**
 * The inbox as rows. Requests for me on one issue that were open together form a group. A group
 * with a pending member is a pending row, with every member answered it is one answered row.
 * Pending rows come newest ask first; answered rows, newest answer first.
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
  return { pending: pending.sort((a, b) => newestAsk(b) - newestAsk(a) || byId(a, b)), answered: answered.sort((a, b) => entryDoneAt(b) - entryDoneAt(a)) }
}

/**
 * The bundles among the requests of one issue: what the inbox shows as a group, by the same rule,
 * each for one recipient. Requests asked alone are not in the result, nor are withdrawn ones.
 */
export function bundlesOf(rs: AgentRequest[]): AgentRequest[][] {
  const byRecipient = new Map<string, AgentRequest[]>()
  for (const r of rs.filter((r) => r.state !== 'withdrawn')) byRecipient.set(r.to, [...(byRecipient.get(r.to) ?? []), r])
  return [...byRecipient.values()]
    .flatMap(clusters)
    .filter((c) => c.length >= GROUP_MIN)
    .map((c) => [...c].sort(byAsked))
}

const DAY_MS = 24 * 60 * 60 * 1000

const entryDoneAt = (e: InboxEntry) => (e.kind === 'one' ? answeredAt(e.request) : Math.max(...e.requests.map(answeredAt)))

/** What a banner on an issue says: the requests still pending in one bundle (or one alone), and which one Answer goes to. */
export type WaitingBanner = { id: string; waiting: AgentRequest[]; answer: string }

/** The banners of the requests on one issue that wait for `me`: one per bundle, one per request outside any. */
export function waitingBanners(rs: AgentRequest[], me: string): WaitingBanner[] {
  const bundles = bundlesOf(rs)
  const inBundle = new Set(bundles.flat().map((r) => r.id))
  const pendingForMe = (r: AgentRequest) => r.state === 'pending' && r.to === me
  return [...bundles, ...rs.filter((r) => pendingForMe(r) && !inBundle.has(r.id)).map((r) => [r])]
    .map((b) => ({ first: b[0]!, waiting: b.filter(pendingForMe) }))
    .filter((b) => b.waiting.length)
    .sort((a, b) => byAsked(a.first, b.first))
    .map(({ first, waiting }) => ({ id: first.id, waiting, answer: waiting[0]!.id }))
}

/** Splits answered rows, newest first, into those answered less than a day ago and the rest. */
export function splitAnswered(entries: InboxEntry[], now = Date.now()): { recent: InboxEntry[]; older: InboxEntry[] } {
  const recent: InboxEntry[] = []
  const older: InboxEntry[] = []
  for (const e of entries) (now - entryDoneAt(e) < DAY_MS ? recent : older).push(e)
  return { recent, older }
}

/** The entry a link opens: the row or group holding the request, or, for a request its asker
 *  withdrew (no longer a row), that request alone, so the detail can say it was withdrawn. */
export function entryFor(id: string, entries: InboxEntry[], all: Record<string, AgentRequest>, me: string): InboxEntry | undefined {
  const found = entries.find((e) => e.id === id) ?? entries.find((e) => e.kind === 'group' && e.requests.some((r) => r.id === id))
  if (found) return found
  const r = all[id]
  return r && r.to === me && r.state === 'withdrawn' ? { kind: 'one', id, request: r } : undefined
}

/** What every number of pending decisions counts, as the Pulse does: the requests that wait for `me`, each of a group on its own. */
export const pendingRequests = (all: AgentRequest[], me: string) => all.filter((r) => r.state === 'pending' && r.to === me)

export const pendingRequestCount = (all: AgentRequest[], me: string) => pendingRequests(all, me).length

export const answeredCount = (rs: AgentRequest[]) => rs.filter((r) => r.state === 'answered').length

const firstLine = (s: string) => s.split('\n')[0] ?? ''

/** One line for a folded section: what was answered. */
export function answerSummary(r: AgentRequest): string {
  return r.answer ? firstLine(summarize(r, r.answer)) || 'Answered' : ''
}

/** The note that came with an answer, shown after it. Nothing when the answer is the words themselves. */
export function answerNote(r: AgentRequest): string {
  const a = r.answer
  if (a?.via === 'elsewhere') return a.where ?? ''
  return a ? firstLine(plainAnswer(noteOfAnswer(a) ?? '')) : ''
}

/** Distinct askers of a group, in the order they first asked. */
export const askers = (rs: AgentRequest[]): string[] => [...new Set(rs.map((r) => r.from))]
