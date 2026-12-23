import { foldTextEdits } from '../replica/coalesce'
import { KIND } from '../replica/reducer'
import type { AgentRequest, Complexity, LinkKind, LogEvent, Mention, Status } from '../replica/types'
import { dayIn, dueAt, type Due } from '../ui/dueDate'
import { bundlesOf } from './requestGroups'

export type Change =
  | { t: 'created' }
  /** A recurring copy was made: by the schedule, not by whoever set it up. */
  | { t: 'createdByRecurrence' }
  | { t: 'moved'; from: string }
  | { t: 'status'; from: Status; to: Status }
  | { t: 'assign'; to: string | null }
  | { t: 'epic'; to: string | null }
  | { t: 'due'; from: Due | null; to: Due | null }
  | { t: 'complexity'; from: Complexity | null; to: Complexity | null }
  | { t: 'label'; label: string; removed: boolean }
  | { t: 'pr'; url: string; removed: boolean }
  /** `to` is the other issue. `incoming`: the link was written from it, and this issue is the one it points at. */
  | { t: 'link'; kind: LinkKind; to: string; removed: boolean; incoming?: true }
  | { t: 'title'; from: string }
  | { t: 'description'; from: string; to: string }
  | { t: 'paused' }
  | { t: 'resumed' }
  | { t: 'claimed'; session: string; label: string | null }
  | { t: 'released' }
  | { t: 'restored' }
  | { t: 'moveUndone' }
  | { t: 'reopened'; requestId: string }
  | { t: 'file'; id: string; name: string; how: 'added' | 'removed' | 'restored' }

export const CREATED_BY_RECURRENCE = 'Created by a recurrence'

export type ActivityItem =
  | { kind: 'line'; ev: LogEvent; change: Change }
  | { kind: 'comment'; ev: LogEvent }
  | { kind: 'request'; ev: LogEvent; requestId: string }
  /** Requests asked together, as one item at the place of the first one asked. `requestIds` is oldest first. */
  | { kind: 'bundle'; ev: LogEvent; requestIds: string[] }

type Pair<T> = { from: T; to: T }

type DueDelta = { due_date?: Pair<string | null>; due_time?: Pair<string | null>; due_tz?: Pair<string | null>; due_at?: Pair<number | null> }

const dayOnly = (day: string | null): Due | null => (day ? { day, time: null } : null)

/**
 * What an event did to the due date, as the reader's own day and time. A day that stayed is not in the event: when a
 * time is put on it or taken off it, that day is the one of the moment in the zone of the time.
 */
function dueChange({ due_date, due_tz, due_at }: DueDelta): Change | null {
  if (!due_at) {
    // The same moment, written in another zone: nobody sees a difference.
    if (!due_date || due_tz) return null
    return { t: 'due', from: dayOnly(due_date.from), to: dayOnly(due_date.to) }
  }
  const keptDay = () => dayIn((due_at.from ?? due_at.to)!, (due_tz?.from ?? due_tz?.to)!)
  const side = (which: 'from' | 'to') => (due_at[which] !== null ? dueAt(due_at[which]) : dayOnly(due_date ? due_date[which] : keptDay()))
  return { t: 'due', from: side('from'), to: side('to') }
}

function changesOf(e: LogEvent): Change[] {
  const p = e.payload as {
    title?: Pair<string>
    description?: Pair<string>
    status?: Pair<Status>
    assignee?: Pair<string | null>
    epic?: Pair<string | null>
    complexity?: Pair<Complexity | null>
    labels?: Pair<string[]>
    pull_requests?: Pair<string[]>
  } & DueDelta
  const out: Change[] = []
  if (p.title) out.push({ t: 'title', from: p.title.from })
  if (p.description) out.push({ t: 'description', from: p.description.from, to: p.description.to })
  if (p.status) out.push({ t: 'status', from: p.status.from, to: p.status.to })
  if (p.assignee) out.push({ t: 'assign', to: p.assignee.to })
  if (p.epic) out.push({ t: 'epic', to: p.epic.to })
  const due = dueChange(p)
  if (due) out.push(due)
  if (p.complexity) out.push({ t: 'complexity', from: p.complexity.from, to: p.complexity.to })
  if (p.labels) {
    for (const l of p.labels.to) if (!p.labels.from.includes(l)) out.push({ t: 'label', label: l, removed: false })
    for (const l of p.labels.from) if (!p.labels.to.includes(l)) out.push({ t: 'label', label: l, removed: true })
  }
  if (p.pull_requests) {
    for (const url of p.pull_requests.to) if (!p.pull_requests.from.includes(url)) out.push({ t: 'pr', url, removed: false })
    for (const url of p.pull_requests.from) if (!p.pull_requests.to.includes(url)) out.push({ t: 'pr', url, removed: true })
  }
  return out
}

/**
 * A claim is news when it starts one: the first, after a release, or by someone
 * else or from another session. Renewals by the same session say nothing.
 */
function claimChange(ev: LogEvent, previous: LogEvent | undefined): Change | null {
  if (ev.kind === KIND.issueReleased) return { t: 'released' }
  const p = ev.payload as { member: string; session: string; label?: string | null }
  const q = previous?.kind === KIND.issueClaimed ? (previous.payload as typeof p) : null
  if (q && q.member === p.member && q.session === p.session) return null
  return { t: 'claimed', session: p.session, label: p.label ?? null }
}

const NO_FILES: ReadonlySet<string> = new Set()
const NO_REQUESTS: Readonly<Record<string, AgentRequest>> = {}

/**
 * The requests that form a bundle (the inbox's group rule) become one item, at the first one's place.
 * A request that is alone, withdrawn or not known stays the item it was.
 */
function foldBundles(items: ActivityItem[], requests: Readonly<Record<string, AgentRequest>>): ActivityItem[] {
  const asked = items.flatMap((i) => (i.kind === 'request' && requests[i.requestId] ? [requests[i.requestId]!] : []))
  const bundleOf = new Map<string, AgentRequest[]>()
  for (const b of bundlesOf(asked)) for (const r of b) bundleOf.set(r.id, b)
  return items.flatMap((item): ActivityItem[] => {
    if (item.kind !== 'request') return [item]
    const bundle = bundleOf.get(item.requestId)
    if (!bundle) return [item]
    return bundle[0]!.id === item.requestId ? [{ kind: 'bundle', ev: item.ev, requestIds: bundle.map((r) => r.id) }] : []
  })
}

/**
 * One entry per thing that happened, oldest first.
 * `held` are files waiting for a comment that is not sent yet: the comment will tell about them.
 * `requests` tell which requests form a bundle; without them every request is an item of its own.
 */
export function activityItems(
  rawHistory: LogEvent[],
  viewed?: string,
  held: ReadonlySet<string> = NO_FILES,
  requests: Readonly<Record<string, AgentRequest>> = NO_REQUESTS,
): ActivityItem[] {
  const history = foldTextEdits(rawHistory)
  const claims = history.filter((e) => e.kind === KIND.issueClaimed || e.kind === KIND.issueReleased)
  // A comment shows the files it carries, so their arrival is not told twice.
  const inComments = new Set(history.flatMap((e) => (e.kind === KIND.commentCreated && Array.isArray(e.payload.attachments) ? (e.payload.attachments as string[]) : [])))
  // A move takes the old issue away as a delete does, so its Undo arrives as a restore.
  let movedAway = false
  const items = history.flatMap((ev): ActivityItem[] => {
    switch (ev.kind) {
      case KIND.fileAdded:
      case KIND.fileRestored:
      case KIND.fileRemoved: {
        const { id, name } = ev.payload as { id: string; name: string }
        const how = ev.kind === KIND.fileRemoved ? 'removed' : ev.kind === KIND.fileRestored ? 'restored' : 'added'
        if (how === 'added' && (inComments.has(id) || held.has(id))) return []
        return [{ kind: 'line', ev, change: { t: 'file', id, name, how } }]
      }
      case KIND.issueClaimed:
      case KIND.issueReleased: {
        const change = claimChange(ev, claims[claims.indexOf(ev) - 1])
        return change ? [{ kind: 'line', ev, change }] : []
      }
      case KIND.issueLinked:
      case KIND.issueUnlinked: {
        const p = ev.payload as { kind: LinkKind; from: string; to: string }
        const removed = ev.kind === KIND.issueUnlinked
        const incoming = viewed !== undefined && p.to === viewed && ev.issue_key !== viewed
        const change: Change = incoming ? { t: 'link', kind: p.kind, to: p.from, removed, incoming } : { t: 'link', kind: p.kind, to: p.to, removed }
        return [{ kind: 'line', ev, change }]
      }
      case KIND.issueCreated:
        return [{ kind: 'line', ev, change: { t: ev.payload.recurrence_id ? 'createdByRecurrence' : 'created' } }]
      case KIND.issueUpdated:
        return changesOf(ev).map((change) => ({ kind: 'line' as const, ev, change }))
      case KIND.issuePaused:
        return [{ kind: 'line', ev, change: { t: 'paused' } }]
      case KIND.issueResumed:
        return [{ kind: 'line', ev, change: { t: 'resumed' } }]
      case KIND.issueMoved:
        return [{ kind: 'line', ev, change: { t: 'moved', from: ev.payload.from as string } }]
      case KIND.issueDeleted:
        movedAway = ev.payload.moved === true
        return []
      case KIND.issueRestored:
        return [{ kind: 'line', ev, change: { t: movedAway ? 'moveUndone' : 'restored' } }]
      case KIND.requestReopened:
        return [{ kind: 'line', ev, change: { t: 'reopened', requestId: ev.payload.id as string } }]
      case KIND.commentCreated:
        return [{ kind: 'comment', ev }]
      case KIND.requestCreated:
        return [{ kind: 'request', ev, requestId: ev.payload.id as string }]
      default:
        return []
    }
  })
  return foldBundles(items, requests)
}

export type MentionItem = { kind: 'mention'; mention: Mention }

/** The activity with each mention of this issue placed at the time it was written. */
export function withMentions(items: ActivityItem[], mentions: Mention[]): (ActivityItem | MentionItem)[] {
  const timeOf = (i: ActivityItem | MentionItem) => (i.kind === 'mention' ? i.mention.at : i.ev.at)
  const out: (ActivityItem | MentionItem)[] = [...items]
  for (const mention of [...mentions].sort((a, b) => a.at - b.at)) {
    const at = out.findIndex((i) => timeOf(i) > mention.at)
    out.splice(at < 0 ? out.length : at, 0, { kind: 'mention', mention })
  }
  return out
}
