import { KIND } from '../../replica/reducer'
import type { LogEvent } from '../../replica/types'

/** What reached me: a comment that names me, a reply to my comment, or a description that names me. */
export type NoticeKind = 'mention' | 'reply' | 'description'

export type Notice = { seq: number; at: number; actor: string; kind: NoticeKind; comment_id: string | null }

/** One issue in my Inbox, as `GET /api/me/inbox` answers it. `notifications` runs oldest first; `latest` is the last. */
export type InboxRow = {
  issue_key: string
  latest: Notice
  /** The raw text of the latest notification, mentions as `@{member_id}`. */
  text: string
  count: number
  unread: boolean
  read_through: number
  archived_through: number
  notifications: Notice[]
}

/** The marks a write sets on one issue: both are 0 or the seq of an event in the log. */
export type InboxMark = { issue_key: string; read_through: number; archived_through: number }

export const WHAT_HAPPENED: Record<NoticeKind, string> = {
  mention: 'mentioned you',
  reply: 'replied to you',
  description: 'mentioned you in the description',
}

/** The server settles a description edit in this event; the web does not reduce it. */
export const ISSUE_TEXT_SETTLED = 'issue.text_settled'
const DESCRIPTION_FIELD = 'description'

export const byNewest = (rows: InboxRow[]) => [...rows].sort((a, b) => b.latest.seq - a.latest.seq)

/** The `+N` of a row: notifications behind the one it shows. */
export const moreCount = (r: InboxRow) => Math.max(0, r.count - 1)

export const unreadCount = (rows: InboxRow[]) => rows.filter((r) => r.unread).length

/** The row that opens once `key` is archived: the one below it, else the one above. */
export function nextAfterArchive(rows: InboxRow[], key: string): string | null {
  const at = rows.findIndex((r) => r.issue_key === key)
  const next = rows[at + 1] ?? rows[at - 1]
  return next ? next.issue_key : null
}

export const readMark = (r: InboxRow): InboxMark => ({ issue_key: r.issue_key, read_through: r.latest.seq, archived_through: r.archived_through })
export const unreadMark = (r: InboxRow): InboxMark => ({ issue_key: r.issue_key, read_through: 0, archived_through: r.archived_through })
export const archiveMark = (r: InboxRow): InboxMark => ({ issue_key: r.issue_key, read_through: r.latest.seq, archived_through: r.latest.seq })
/** What Undo sends: the marks the row had before. */
export const previousMark = (r: InboxRow): InboxMark => ({ issue_key: r.issue_key, read_through: r.read_through, archived_through: r.archived_through })

export type BulkAction = 'read-all' | 'archive-read' | 'archive-all'

/** The rows a bulk action changes; none means the action would do nothing. */
export function bulkTargets(rows: InboxRow[], action: BulkAction): InboxRow[] {
  if (action === 'read-all') return rows.filter((r) => r.unread)
  if (action === 'archive-read') return rows.filter((r) => !r.unread)
  return rows
}

/**
 * The rows once `marks` are set, before the server answers. `had` holds rows as they were before an
 * action, so the Undo of an archive can put a row back that is no longer listed.
 */
export function applyMarks(rows: InboxRow[], marks: InboxMark[], had: InboxRow[] = []): InboxRow[] {
  const byKey = new Map(had.map((r) => [r.issue_key, r]))
  for (const r of rows) byKey.set(r.issue_key, r)
  const markOf = new Map(marks.map((m) => [m.issue_key, m]))
  const out: InboxRow[] = []
  for (const r of byKey.values()) {
    const m = markOf.get(r.issue_key)
    if (!m) {
      if (rows.includes(r)) out.push(r)
      continue
    }
    if (r.latest.seq <= m.archived_through) continue
    out.push({ ...r, read_through: m.read_through, archived_through: m.archived_through, unread: r.latest.seq > m.read_through })
  }
  return byNewest(out)
}

/** What on the issue page reached me: its comments by id, the description, and the newest (null: the description). */
export type ForYou = { comments: Set<string>; description: boolean; newest: string | null }

export function forYou(r: InboxRow): ForYou {
  const comments = new Set(r.notifications.flatMap((n) => (n.comment_id ? [n.comment_id] : [])))
  return { comments, description: r.notifications.some((n) => n.kind === 'description'), newest: r.latest.comment_id }
}

/** Rows come and go with what a member can see. */
const VISIBILITY_KINDS = new Set<string>([KIND.issueDeleted, KIND.issueRestored, KIND.projectDeleted, KIND.projectRestored, KIND.projectAgentInvited, KIND.projectAgentRemoved, KIND.projectAgentAccess])

/** Whether an event from the log can change my rows, so they are fetched again. */
export function touchesInbox(e: LogEvent, me: string): boolean {
  const p = e.payload ?? {}
  if (e.kind === KIND.inboxMarked) return e.actor === me
  if (e.kind === KIND.commentCreated) return e.actor !== me && (!!p.mentions?.includes(me) || p.reply_to_author === me)
  if (e.kind === ISSUE_TEXT_SETTLED) return e.actor !== me && p.field === DESCRIPTION_FIELD && !!p.mentions?.includes(me)
  return VISIBILITY_KINDS.has(e.kind)
}
