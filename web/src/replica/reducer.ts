import { issueKeys } from './mentions'
import {
  EMPTY_REPLICA,
  type AgentAccess,
  type AgentRequest,
  type Answer,
  type AnswerDraft,
  type Claim,
  type Epic,
  type Issue,
  type IssueFile,
  type IssueLink,
  type LogEvent,
  type Mention,
  type Project,
  type Recurrence,
  type RecurrenceTemplate,
  type Replica,
  type ServerRequest,
  type Snapshot,
  type Status,
  type View,
} from './types'

export const KIND = {
  memberJoined: 'member.joined',
  memberUpdated: 'member.updated',
  memberRevoked: 'member.revoked',
  projectCreated: 'project.created',
  projectUpdated: 'project.updated',
  projectDeleted: 'project.deleted',
  projectRestored: 'project.restored',
  projectAgentInvited: 'project.agent_invited',
  projectAgentRemoved: 'project.agent_removed',
  projectAgentAccess: 'project.agent_access',
  epicCreated: 'epic.created',
  epicUpdated: 'epic.updated',
  epicDeleted: 'epic.deleted',
  epicRestored: 'epic.restored',
  viewCreated: 'view.created',
  viewUpdated: 'view.updated',
  viewDeleted: 'view.deleted',
  viewRestored: 'view.restored',
  labelCreated: 'label.created',
  issueCreated: 'issue.created',
  issueUpdated: 'issue.updated',
  issueRanked: 'issue.ranked',
  issuePaused: 'issue.paused',
  issueResumed: 'issue.resumed',
  issueDeleted: 'issue.deleted',
  issueRestored: 'issue.restored',
  issueMoved: 'issue.moved',
  issueLinked: 'issue.linked',
  issueUnlinked: 'issue.unlinked',
  issueClaimed: 'issue.claimed',
  issueReleased: 'issue.released',
  /** The server settles a run of text saves in it; the replica keeps nothing of it. */
  issueTextSettled: 'issue.text_settled',
  commentCreated: 'comment.created',
  fileAdded: 'file.added',
  fileRemoved: 'file.removed',
  fileRestored: 'file.restored',
  requestCreated: 'request.created',
  requestAnswered: 'request.answered',
  requestResolved: 'request.resolved',
  requestReopened: 'request.reopened',
  /** A member's own Inbox marks: only their stream carries it, and the replica keeps nothing of it. */
  inboxMarked: 'inbox.marked',
  recurrenceCreated: 'recurrence.created',
  recurrenceUpdated: 'recurrence.updated',
  recurrenceDeleted: 'recurrence.deleted',
  recurrenceRestored: 'recurrence.restored',
  /** My push settings, whole: only my stream carries it, and the replica keeps nothing of it (the Notifications section follows it). */
  notificationsUpdated: 'notifications.updated',
  /** The replica holds one workspace and not its name or its roles: of these it keeps only who is in and who is out. */
  workspaceCreated: 'workspace.created',
  workspaceUpdated: 'workspace.updated',
  workspaceMemberAdded: 'workspace.member_added',
  workspaceRoleChanged: 'workspace.role_changed',
  workspaceMemberRemoved: 'workspace.member_removed',
  workspaceDeleted: 'workspace.deleted',
  workspaceRestored: 'workspace.restored',
  projectTransferred: 'project.transferred',
} as const

/** Events a local (not yet confirmed) change uses. They carry no seq of the log. */
export const LOCAL_SEQ = 0

const toRequest = (r: ServerRequest): AgentRequest => ({ ...r, blocks: r.blocks ?? [], answer: r.answer ?? null })

/** The metadata the replica keeps of a file: the server's `url` and `markdown` are built from the id, not stored. */
const toFile = (f: IssueFile): IssueFile => ({
  id: f.id,
  issue_key: f.issue_key,
  ...(f.comment_id ? { comment_id: f.comment_id } : {}),
  name: f.name,
  size: f.size,
  type: f.type,
  sha256: f.sha256,
  by: f.by,
  at: f.at,
})

const byId = <T extends { id: string }>(rows: T[] = []): Record<string, T> => Object.fromEntries(rows.map((x) => [x.id, x]))

export function fromSnapshot(s: Snapshot): Replica {
  return {
    ...EMPTY_REPLICA,
    seq: s.seq,
    members: Object.fromEntries(s.members.map((m) => [m.id, m])),
    projects: Object.fromEntries(s.projects.map((p) => [p.id, p])),
    epics: Object.fromEntries(s.epics.map((e) => [e.id, e])),
    views: byId(s.views),
    labels: s.labels,
    issues: Object.fromEntries(s.issues.map((i) => [i.key, i])),
    requests: Object.fromEntries((s.requests ?? []).map((r) => [r.id, toRequest(r)])),
    links: s.links ?? [],
    mentions: s.mentions ?? [],
    files: Object.fromEntries((s.files ?? []).map((f) => [f.id, toFile(f)])),
    recurrences: Object.fromEntries((s.recurrences ?? []).map((r) => [r.id, toRecurrence(r)])),
  }
}

/** The definition of a recurrence: what an event or a read carries besides it (`from_issue`, `next_at`…) is not kept. */
export const toRecurrence = (r: Recurrence): Recurrence => ({
  id: r.id,
  project_id: r.project_id,
  text: r.text,
  rule: r.rule,
  rule_kind: r.rule_kind,
  sentence: r.sentence,
  tz: r.tz,
  starts_at: r.starts_at,
  template: {
    title: r.template.title,
    description: r.template.description ?? '',
    labels: r.template.labels ?? [],
    assignee_id: r.template.assignee_id ?? null,
    epic_id: r.template.epic_id ?? null,
    complexity: r.template.complexity ?? null,
  },
  paused: r.paused,
  maker_id: r.maker_id,
  created_at: r.created_at,
  updated_at: r.updated_at,
})

/** The fields of `recurrence.updated` that sit on the definition itself; the template's fields sit beside them by their own names. */
const RECURRENCE_FIELDS = ['text', 'rule', 'rule_kind', 'sentence', 'tz', 'starts_at', 'paused', 'maker_id'] as const
const TEMPLATE_FIELDS = ['title', 'description', 'labels', 'assignee_id', 'epic_id', 'complexity'] as const

type Delta = { from: unknown; to: unknown } | undefined

function recurrenceUpdated(s: Replica, e: LogEvent): Replica {
  const p = e.payload as Record<string, Delta> & { id: string }
  const r = s.recurrences[p.id]
  if (!r) return s
  const changed = <K extends string>(fields: readonly K[]) =>
    Object.fromEntries(fields.filter((f) => p[f] !== undefined).map((f) => [f, p[f]!.to]))
  const template: RecurrenceTemplate = { ...r.template, ...changed(TEMPLATE_FIELDS) }
  const next: Recurrence = { ...r, ...changed(RECURRENCE_FIELDS), template, updated_at: e.at }
  return { ...s, recurrences: { ...s.recurrences, [r.id]: next } }
}

const VIEW_FIELDS = ['name', 'filters', 'rank'] as const

/** The server says a display whole; a local change says only its own keys, and the rest stays as it is by then. */
function viewUpdated(s: Replica, e: LogEvent): Replica {
  const p = e.payload as Record<string, Delta> & { id: string }
  const v = s.views[p.id]
  if (!v) return s
  const changed = Object.fromEntries(VIEW_FIELDS.filter((f) => p[f] !== undefined).map((f) => [f, p[f]!.to]))
  const display = p.display ? { ...v.display, ...(p.display.to as Partial<View['display']>) } : v.display
  return { ...s, views: { ...s.views, [v.id]: { ...v, ...changed, display } } }
}

/** A new recurrence; the issue it was made from, if any, becomes its first copy. */
function recurrenceCreated(s: Replica, e: LogEvent): Replica {
  const r = toRecurrence(e.payload)
  const from: Issue | undefined = e.payload.from_issue ? s.issues[e.payload.from_issue] : undefined
  const issues = from ? { ...s.issues, [from.key]: { ...from, recurrence_id: r.id } } : s.issues
  return { ...s, issues, recurrences: { ...s.recurrences, [r.id]: r } }
}

export function applyEvents(state: Replica, events: LogEvent[]): Replica {
  return events.reduce(applyEvent, state)
}

const KNOWN_KINDS = new Set<string>(Object.values(KIND))

/** Whether this bundle knows how to reduce the event. An unknown one is skipped, so a cache past it would lose it. */
export const isKnownKind = (kind: string) => KNOWN_KINDS.has(kind)

/** One event, applied once: an event the replica already holds changes nothing. */
export function applyEvent(state: Replica, e: LogEvent): Replica {
  if (e.seq !== LOCAL_SEQ && e.seq <= state.seq) return state
  const next = reduce(state, e)
  return e.seq > next.seq ? { ...next, seq: e.seq } : next
}

function reduce(s: Replica, e: LogEvent): Replica {
  const p = e.payload ?? {}
  switch (e.kind) {
    case KIND.memberJoined:
      return { ...s, members: { ...s.members, [p.id]: { ...p, created_at: e.at, revoked_at: null } } }
    case KIND.memberUpdated: {
      const m = s.members[p.id]
      if (!m) return s
      const patch: Partial<typeof m> = {}
      if (p.name) patch.name = p.name.to
      if (p.short) patch.short = p.short.to
      if (p.avatar) patch.avatar = p.avatar.to
      if (p.avatar_image) patch.avatar_image = p.avatar_image.to || null
      if (p.connected_by) patch.connected_by = p.connected_by.to
      return { ...s, members: { ...s.members, [m.id]: { ...m, ...patch } } }
    }
    case KIND.memberRevoked:
      return memberGone(s, p.id, e.at)
    case KIND.workspaceMemberRemoved:
      return memberGone(s, p.member, e.at)
    case KIND.workspaceMemberAdded:
      return memberGone(s, p.member, null)
    case KIND.projectCreated:
      return {
        ...s,
        projects: {
          ...s.projects,
          [p.id]: {
            id: p.id,
            key: p.key,
            name: p.name,
            next_number: 1,
            created_at: e.at,
            agent_access: p.owner_id ? 'selected' : 'all',
            ...(p.owner_id ? { owner_id: p.owner_id } : {}),
          },
        },
      }
    case KIND.projectUpdated: {
      const pr = s.projects[p.id]
      if (!pr || !(p.name || p.icon || p.key)) return s
      const { icon: _old, ...rest } = pr
      const icon = p.icon ? p.icon.to : pr.icon
      const next: Project = {
        ...rest,
        ...(p.key ? { key: p.key.to } : {}),
        ...(p.name ? { name: p.name.to } : {}),
        ...(icon ? { icon } : {}),
      }
      return { ...s, projects: { ...s.projects, [pr.id]: next } }
    }
    case KIND.projectDeleted:
    // Only a transfer out of the workspace gets here: one into it reads the snapshot again.
    case KIND.projectTransferred:
      return projectDeleted(s, p.id)
    case KIND.projectRestored: {
      const restored = {
        ...s,
        projects: { ...s.projects, [p.id]: p.project as Project },
        epics: { ...s.epics, ...Object.fromEntries((p.epics as Epic[]).map((x) => [x.id, x])) },
        // Absent on a delete logged before views.
        views: { ...s.views, ...byId(p.views as View[] | undefined) },
      }
      return (p.issues as IssueSlice[]).reduce(issueRestored, restored)
    }
    case KIND.projectAgentInvited:
    case KIND.projectAgentRemoved: {
      const pr = s.projects[p.id]
      if (!pr) return s
      const had = pr.agents ?? []
      const agents =
        e.kind === KIND.projectAgentInvited
          ? had.includes(p.member) ? had : [...had, p.member]
          : had.filter((id) => id !== p.member)
      return { ...s, projects: { ...s.projects, [pr.id]: { ...pr, agents } } }
    }
    case KIND.projectAgentAccess: {
      const pr = s.projects[p.id]
      if (!pr) return s
      const { agents: _list, ...rest } = pr
      const access: AgentAccess = p.access
      const next: Project = access === 'all' ? { ...rest, agent_access: access } : { ...rest, agent_access: access, agents: p.agents ?? [] }
      return { ...s, projects: { ...s.projects, [pr.id]: next } }
    }
    case KIND.epicCreated:
      return { ...s, epics: { ...s.epics, [p.id]: { id: p.id, project_id: p.project_id, name: p.name, description: p.description ?? '', created_at: e.at, archived: false } } }
    case KIND.epicUpdated: {
      const ep = s.epics[p.id]
      if (!ep) return s
      return { ...s, epics: { ...s.epics, [ep.id]: { ...ep, name: p.name?.to ?? ep.name, description: p.description?.to ?? ep.description, archived: p.archived ?? ep.archived } } }
    }
    case KIND.epicDeleted: {
      const { [p.id]: _gone, ...epics } = s.epics
      return { ...s, epics }
    }
    case KIND.epicRestored: {
      const epic: Epic = { id: p.id, project_id: p.project_id, name: p.name, description: p.description ?? '', created_at: p.created_at, archived: p.archived ?? false }
      return { ...s, epics: { ...s.epics, [epic.id]: epic } }
    }
    case KIND.viewCreated:
    case KIND.viewRestored:
      return { ...s, views: { ...s.views, [p.id]: p as View } }
    case KIND.viewUpdated:
      return viewUpdated(s, e)
    case KIND.viewDeleted: {
      const { [p.id]: _gone, ...views } = s.views
      return { ...s, views }
    }
    case KIND.recurrenceCreated:
      return recurrenceCreated(s, e)
    case KIND.recurrenceUpdated:
      return recurrenceUpdated(s, e)
    case KIND.recurrenceDeleted: {
      const { [p.id]: _gone, ...recurrences } = s.recurrences
      return { ...s, recurrences }
    }
    case KIND.recurrenceRestored:
      return { ...s, recurrences: { ...s.recurrences, [p.id]: toRecurrence(p) } }
    case KIND.labelCreated:
      return s.labels.includes(p.name) ? s : { ...s, labels: [...s.labels, p.name] }
    case KIND.issueCreated:
      return issueCreated(s, e)
    case KIND.issueRanked: {
      const i = e.issue_key ? s.issues[e.issue_key] : undefined
      return i ? { ...s, issues: { ...s.issues, [i.key]: { ...i, rank: p.rank } } } : s
    }
    case KIND.issueDeleted:
      return issueDeleted(s, e)
    case KIND.issueRestored:
      return e.issue_key ? withHistory(issueRestored(s, p as IssueSlice), e.issue_key, e) : s
    case KIND.issueMoved:
      return e.issue_key ? withHistory(issueMoved(s, p as IssueSlice), e.issue_key, e) : s
    case KIND.issueLinked:
    case KIND.issueUnlinked:
      return onLink(s, e)
    case KIND.issueClaimed:
    case KIND.issueReleased:
      return onClaim(s, e)
    case KIND.fileAdded:
    case KIND.fileRestored:
    case KIND.fileRemoved:
      return onFile(s, e)
    case KIND.issueUpdated:
    case KIND.commentCreated:
    case KIND.issuePaused:
    case KIND.issueResumed:
    case KIND.requestCreated:
    case KIND.requestAnswered:
    case KIND.requestResolved:
    case KIND.requestReopened:
      return onIssue(s, e)
    default:
      return s
  }
}

/** Someone is out of the workspace since `at`, or in it with null. Their name stays for what they wrote. */
function memberGone(s: Replica, id: string, at: number | null): Replica {
  const m = s.members[id]
  return m ? { ...s, members: { ...s.members, [id]: { ...m, revoked_at: at } } } : s
}

function issueCreated(s: Replica, e: LogEvent): Replica {
  const p = e.payload
  const key = e.issue_key
  if (!key) return s
  const issue: Issue = {
    key,
    project_id: p.project_id,
    number: p.number,
    epic_id: p.epic_id ?? null,
    title: p.title,
    description: p.description ?? '',
    status: p.status,
    assignee_id: p.assignee_id ?? null,
    due_date: p.due_date ?? null,
    due_time: p.due_time ?? null,
    due_tz: p.due_tz ?? null,
    due_at: p.due_at ?? null,
    complexity: p.complexity ?? null,
    labels: p.labels ?? [],
    pull_requests: [],
    rank: p.rank,
    creator_id: e.actor,
    created_at: e.at,
    updated_at: e.at,
    paused_by: null,
    paused_at: null,
    claim: null,
    ...(p.recurrence_id ? { recurrence_id: p.recurrence_id } : {}),
    ...(p.occurrence_at != null ? { occurrence_at: p.occurrence_at } : {}),
  }
  const created = { ...s, projects: counted(s.projects, issue), issues: { ...s.issues, [key]: issue } }
  return withHistory({ ...created, mentions: describedMentions(created.mentions, e, key, issue.description) }, key, e)
}

/** The projects once `issue` has taken its number in its own. */
function counted(projects: Replica['projects'], issue: Issue): Replica['projects'] {
  const project = projects[issue.project_id]
  return project ? { ...projects, [project.id]: { ...project, next_number: Math.max(project.next_number, issue.number + 1) } } : projects
}

/** The project goes with its epics, views, issues, their requests and their history. */
function projectDeleted(s: Replica, id: string): Replica {
  if (!s.projects[id]) return s
  const keep = <T,>(rec: Record<string, T>, drop: (v: T) => boolean) =>
    Object.fromEntries(Object.entries(rec).filter(([, v]) => !drop(v)))
  const gone = new Set(Object.values(s.issues).filter((i) => i.project_id === id).map((i) => i.key))
  const { [id]: _project, ...projects } = s.projects
  return {
    ...s,
    projects,
    epics: keep(s.epics, (e) => e.project_id === id),
    views: keep(s.views, (v) => v.project_id === id),
    issues: keep(s.issues, (i) => i.project_id === id),
    requests: keep(s.requests, (r) => gone.has(r.issue_key)),
    files: keep(s.files, (f) => gone.has(f.issue_key)),
    links: s.links.filter((l) => !gone.has(l.from) && !gone.has(l.to)),
    mentions: s.mentions.filter((m) => !gone.has(m.from) && !gone.has(m.to)),
    history: Object.fromEntries(Object.entries(s.history).filter(([k]) => !gone.has(k))),
  }
}

/** The issue, its requests and its history leave the replica. Comments live in the history. */
function issueDeleted(s: Replica, e: LogEvent): Replica {
  const key = e.issue_key
  if (!key || !s.issues[key]) return s
  const { [key]: _issue, ...issues } = s.issues
  const { [key]: _history, ...history } = s.history
  const requests = Object.fromEntries(Object.entries(s.requests).filter(([, r]) => r.issue_key !== key))
  const links = s.links.filter((l) => l.from !== key && l.to !== key)
  const mentions = s.mentions.filter((m) => m.from !== key && m.to !== key)
  const files = Object.fromEntries(Object.entries(s.files).filter(([, f]) => f.issue_key !== key))
  return { ...s, issues, requests, links, mentions, files, history }
}

/** What an issue's delete took, as `issue.restored` and `project.restored` carry it back. Rows keep their log `seq`. */
export type IssueSlice = {
  issue: Issue
  requests: (ServerRequest & { seq?: number })[]
  links: (IssueLink & { seq?: number })[]
  mentions: (Mention & { seq?: number })[]
  /** Absent on a restore logged before files. */
  files?: (IssueFile & { seq?: number })[]
}

/** The issue comes back with its requests, links and mentions. Its comments are in its history, read when it opens. */
function issueRestored(s: Replica, slice: IssueSlice): Replica {
  const issue: Issue = { ...slice.issue, claim: null }
  const requests = { ...s.requests }
  for (const { seq: _seq, ...r } of slice.requests ?? []) requests[r.id] = toRequest(r)
  const links = [...s.links]
  for (const { seq: _seq, ...l } of slice.links ?? []) if (!links.some((x) => sameLink(x, l))) links.push(l)
  const mentions = [...s.mentions]
  for (const { seq: _seq, ...m } of slice.mentions ?? []) {
    if (!mentions.some((x) => x.from === m.from && x.to === m.to && x.comment_id === m.comment_id)) mentions.push(m)
  }
  const files = { ...s.files }
  for (const { seq: _seq, ...f } of slice.files ?? []) files[f.id] = toFile(f)
  return { ...s, issues: { ...s.issues, [issue.key]: issue }, requests, links, mentions, files }
}

/** An issue moved here from another project: all it brought, under a new key that used up a number. */
function issueMoved(s: Replica, slice: IssueSlice): Replica {
  return issueRestored({ ...s, projects: counted(s.projects, slice.issue) }, slice)
}

const sameLink = (a: IssueLink, b: IssueLink) => a.kind === b.kind && a.from === b.from && a.to === b.to

/**
 * A link joins two issues without editing either: `updated_at` stays. The server stores the event
 * once, on `from`, and both issues show it in their history; so does this.
 */
function onLink(s: Replica, e: LogEvent): Replica {
  const link: IssueLink = { kind: e.payload.kind, from: e.payload.from, to: e.payload.to }
  const links =
    e.kind === KIND.issueLinked
      ? s.links.some((l) => sameLink(l, link))
        ? s.links
        : [...s.links, link]
      : s.links.filter((l) => !sameLink(l, link))
  const next = { ...s, links }
  const sides = [e.issue_key, link.to].filter((key, i, all): key is string => !!key && !!s.issues[key] && all.indexOf(key) === i)
  return sides.reduce((r, key) => withHistory(r, key, e), next)
}

const named = (from: string, text: string) => issueKeys(text).filter((to) => to !== from)

/** The description names exactly the keys of `text`: one it dropped goes, one it still names keeps the time it was first written. */
function describedMentions(all: Mention[], e: LogEvent, from: string, text: string): Mention[] {
  const now = named(from, text)
  const own = (m: Mention) => m.from === from && m.comment_id === null
  const kept = all.filter((m) => !own(m) || now.includes(m.to))
  const had = all.filter(own).map((m) => m.to)
  const added = now.filter((to) => !had.includes(to)).map((to): Mention => ({ from, to, comment_id: null, actor: e.actor, at: e.at }))
  return added.length || kept.length !== all.length ? [...kept, ...added] : all
}

function commentMentions(all: Mention[], e: LogEvent, from: string, id: string, body: string): Mention[] {
  const added = named(from, body).map((to): Mention => ({ from, to, comment_id: id, actor: e.actor, at: e.at }))
  return added.length ? [...all, ...added] : all
}

const CLOSED: Status[] = ['done', 'canceled']

/** A claim or a release changes who handles the issue, not the issue: `updated_at` stays. */
function onClaim(s: Replica, e: LogEvent): Replica {
  const key = e.issue_key
  const issue = key ? s.issues[key] : undefined
  if (!key || !issue) return s
  const p = e.payload ?? {}
  const claim: Claim | null =
    e.kind === KIND.issueClaimed
      ? { member: p.member, session: p.session, label: p.label ?? null, url: p.url ?? null, expires_at: p.expires_at, renewed_at: e.at }
      : null
  return withHistory({ ...s, issues: { ...s.issues, [key]: { ...issue, claim } } }, key, e)
}

/** The files a comment names now belong to it. */
function takenByComment(files: Record<string, IssueFile>, comment: string, ids: unknown): Record<string, IssueFile> {
  if (!Array.isArray(ids) || !ids.length) return files
  const next = { ...files }
  for (const id of ids) if (next[id]) next[id] = { ...next[id]!, comment_id: comment }
  return next
}

/** A file comes (added, restored) or goes (removed). Either way it is a change of the issue, and in its history. */
function onFile(s: Replica, e: LogEvent): Replica {
  const key = e.issue_key
  const issue = key ? s.issues[key] : undefined
  if (!key || !issue) return s
  const file = toFile(e.payload as IssueFile)
  const files = { ...s.files }
  if (e.kind === KIND.fileRemoved) delete files[file.id]
  else files[file.id] = file
  return withHistory({ ...s, issues: { ...s.issues, [key]: { ...issue, updated_at: e.at } }, files }, key, e)
}

/**
 * What an `issue.updated` says about labels. The server's says the whole set, `from` and `to`. A local one also names
 * what it adds and removes: that goes on whatever the issue has by then, so nobody else's label drops off the screen.
 */
export type LabelChange = { from: string[]; to: string[]; add?: string[]; remove?: string[] }

/** As the server matches label names. */
export const hasLabel = (labels: string[], name: string) => labels.some((l) => l.toLowerCase() === name.toLowerCase())

export function labelsAfter(labels: string[], change: Partial<LabelChange>): string[] {
  const { add, remove } = change
  if (!add && !remove) return change.to!
  const next = [...labels, ...(add ?? []).filter((n) => !hasLabel(labels, n))]
  return next.filter((l) => !hasLabel(remove ?? [], l))
}

/** Events that belong to an issue's history and move its `updated_at`. */
function onIssue(s: Replica, e: LogEvent): Replica {
  const key = e.issue_key
  const issue = key ? s.issues[key] : undefined
  if (!key || !issue) return s
  const p = e.payload ?? {}
  let next: Issue = { ...issue, updated_at: e.at }
  let requests = s.requests
  let mentions = s.mentions
  let files = s.files
  switch (e.kind) {
    case KIND.commentCreated:
      mentions = commentMentions(mentions, e, key, p.id, String(p.body ?? ''))
      files = takenByComment(files, p.id, p.attachments)
      break
    case KIND.issueUpdated:
      if (p.title) next.title = p.title.to
      if (p.description) next.description = p.description.to
      if (p.description) mentions = describedMentions(mentions, e, key, p.description.to)
      if (p.status) next.status = p.status.to
      // Done and Canceled end a claim. The server's `issue.released` follows; this shows it at once.
      if (p.status && CLOSED.includes(p.status.to)) next.claim = null
      if (p.assignee) next.assignee_id = p.assignee.to
      if (p.epic) next.epic_id = p.epic.to
      if (p.due_date) next.due_date = p.due_date.to
      if (p.due_time) next.due_time = p.due_time.to
      if (p.due_tz) next.due_tz = p.due_tz.to
      if (p.due_at) next.due_at = p.due_at.to
      if (p.complexity) next.complexity = p.complexity.to
      if (p.labels) next.labels = labelsAfter(issue.labels, p.labels)
      if (p.pull_requests) next.pull_requests = p.pull_requests.to
      break
    case KIND.issuePaused:
      next = { ...next, paused_by: e.actor, paused_at: e.at }
      break
    case KIND.issueResumed:
      next = { ...next, paused_by: null, paused_at: null }
      break
    case KIND.requestCreated:
      requests = {
        ...requests,
        [p.id]: { id: p.id, issue_key: key, from: e.actor, to: p.to, title: p.title, ...(p.app ? { app: p.app } : {}), blocks: p.blocks ?? [], state: 'pending', answer: null, created_at: e.at },
      }
      break
    case KIND.requestAnswered: {
      const r = requests[p.id]
      if (r) requests = { ...requests, [r.id]: { ...r, state: 'answered', answer: toAnswer(p, e) } }
      break
    }
    case KIND.requestReopened: {
      const r = requests[p.id]
      if (r) requests = { ...requests, [r.id]: { ...r, state: 'pending', answer: null } }
      break
    }
    case KIND.requestResolved: {
      const r = requests[p.id]
      if (!r) break
      requests = {
        ...requests,
        [r.id]:
          p.outcome === 'withdrawn'
            ? { ...r, state: 'withdrawn', withdrawal: { reason: p.reason, at: e.at, by: e.actor } }
            : { ...r, state: 'answered', answer: { ...toAnswer(p.answer ?? {}, e), via: 'elsewhere', where: p.where } },
      }
      break
    }
  }
  return withHistory({ ...s, requests, mentions, files, issues: { ...s.issues, [key]: next } }, key, e)
}

/** The answer an event carries: values or own words, by the event's actor at its time. */
function toAnswer(p: AnswerDraft, e: LogEvent): Answer {
  return { ...(p.values ? { values: p.values } : {}), ...(p.words ? { words: p.words } : {}), at: e.at, by: e.actor }
}

const bySeq = (a: LogEvent, b: LogEvent) => a.seq - b.seq

function withHistory(s: Replica, key: string, e: LogEvent): Replica {
  const list = s.history[key] ?? []
  // The history fetch may have brought it before the stream did.
  if (e.seq !== LOCAL_SEQ && list.some((x) => x.seq === e.seq)) return s
  return { ...s, history: { ...s.history, [key]: [...list, e] } }
}

/** Fold the history fetched for one issue into what already arrived live: each event once, in log order. */
export function mergeHistory(s: Replica, key: string, loaded: LogEvent[]): Replica {
  const have = s.history[key] ?? []
  // The server folds a run of text saves into its last event, so for a seq both have, the fetched one knows more.
  const fetched = new Set(loaded.map((e) => e.seq))
  const merged = [...loaded, ...have.filter((e) => e.seq === LOCAL_SEQ || !fetched.has(e.seq))].sort((a, b) => (a.seq === LOCAL_SEQ ? 1 : b.seq === LOCAL_SEQ ? -1 : bySeq(a, b)))
  return { ...s, history: { ...s.history, [key]: merged } }
}
