import { foldTextEdits } from '../replica/coalesce'
import { KIND } from '../replica/reducer'
import type { LogEvent, Status } from '../replica/types'
import type { TimelineOrder } from '../ui/state'

export type Change =
  | { t: 'created' }
  | { t: 'status'; from: Status; to: Status }
  | { t: 'assign'; to: string | null }
  | { t: 'epic'; to: string | null }
  | { t: 'label'; label: string; removed: boolean }
  | { t: 'title'; from: string }
  | { t: 'description'; from: string }
  | { t: 'paused' }
  | { t: 'resumed' }
  | { t: 'claimed'; session: string; label: string | null }
  | { t: 'released' }

export type ActivityItem =
  | { kind: 'line'; ev: LogEvent; change: Change }
  | { kind: 'comment'; ev: LogEvent }
  | { kind: 'request'; ev: LogEvent; requestId: string }

type Pair<T> = { from: T; to: T }

function changesOf(e: LogEvent): Change[] {
  const p = e.payload as {
    title?: Pair<string>
    description?: Pair<string>
    status?: Pair<Status>
    assignee?: Pair<string | null>
    epic?: Pair<string | null>
    labels?: Pair<string[]>
  }
  const out: Change[] = []
  if (p.title) out.push({ t: 'title', from: p.title.from })
  if (p.description) out.push({ t: 'description', from: p.description.from })
  if (p.status) out.push({ t: 'status', from: p.status.from, to: p.status.to })
  if (p.assignee) out.push({ t: 'assign', to: p.assignee.to })
  if (p.epic) out.push({ t: 'epic', to: p.epic.to })
  if (p.labels) {
    for (const l of p.labels.to) if (!p.labels.from.includes(l)) out.push({ t: 'label', label: l, removed: false })
    for (const l of p.labels.from) if (!p.labels.to.includes(l)) out.push({ t: 'label', label: l, removed: true })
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

/** One entry per thing that happened, oldest first; newest first reverses the lot. */
export function activityItems(rawHistory: LogEvent[], order: TimelineOrder): ActivityItem[] {
  const history = foldTextEdits(rawHistory)
  const claims = history.filter((e) => e.kind === KIND.issueClaimed || e.kind === KIND.issueReleased)
  const items = history.flatMap((ev): ActivityItem[] => {
    switch (ev.kind) {
      case KIND.issueClaimed:
      case KIND.issueReleased: {
        const change = claimChange(ev, claims[claims.indexOf(ev) - 1])
        return change ? [{ kind: 'line', ev, change }] : []
      }
      case KIND.issueCreated:
        return [{ kind: 'line', ev, change: { t: 'created' } }]
      case KIND.issueUpdated:
        return changesOf(ev).map((change) => ({ kind: 'line' as const, ev, change }))
      case KIND.issuePaused:
        return [{ kind: 'line', ev, change: { t: 'paused' } }]
      case KIND.issueResumed:
        return [{ kind: 'line', ev, change: { t: 'resumed' } }]
      case KIND.commentCreated:
        return [{ kind: 'comment', ev }]
      case KIND.requestCreated:
        return [{ kind: 'request', ev, requestId: ev.payload.id as string }]
      default:
        return []
    }
  })
  return order === 'newest' ? items.reverse() : items
}
