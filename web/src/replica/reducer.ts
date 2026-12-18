import {
  EMPTY_REPLICA,
  type AgentRequest,
  type Answer,
  type Claim,
  type Issue,
  type LogEvent,
  type Replica,
  type ServerRequest,
  type Snapshot,
  type Status,
} from './types'

export const KIND = {
  memberJoined: 'member.joined',
  memberUpdated: 'member.updated',
  memberRevoked: 'member.revoked',
  projectCreated: 'project.created',
  projectUpdated: 'project.updated',
  projectDeleted: 'project.deleted',
  epicCreated: 'epic.created',
  epicUpdated: 'epic.updated',
  epicDeleted: 'epic.deleted',
  labelCreated: 'label.created',
  issueCreated: 'issue.created',
  issueUpdated: 'issue.updated',
  issueRanked: 'issue.ranked',
  issuePaused: 'issue.paused',
  issueResumed: 'issue.resumed',
  issueDeleted: 'issue.deleted',
  issueClaimed: 'issue.claimed',
  issueReleased: 'issue.released',
  commentCreated: 'comment.created',
  requestCreated: 'request.created',
  requestAnswered: 'request.answered',
  requestResolved: 'request.resolved',
} as const

/** Events a local (not yet confirmed) change uses. They carry no seq of the log. */
export const LOCAL_SEQ = 0

const toRequest = (r: ServerRequest): AgentRequest => ({ ...r, options: r.options ?? [], answer: r.answer ?? null })

export function fromSnapshot(s: Snapshot): Replica {
  return {
    ...EMPTY_REPLICA,
    seq: s.seq,
    members: Object.fromEntries(s.members.map((m) => [m.id, m])),
    projects: Object.fromEntries(s.projects.map((p) => [p.id, p])),
    epics: Object.fromEntries(s.epics.map((e) => [e.id, e])),
    labels: s.labels,
    issues: Object.fromEntries(s.issues.map((i) => [i.key, i])),
    requests: Object.fromEntries((s.requests ?? []).map((r) => [r.id, toRequest(r)])),
  }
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
      return { ...s, members: { ...s.members, [m.id]: { ...m, ...patch } } }
    }
    case KIND.memberRevoked: {
      const m = s.members[p.id]
      return m ? { ...s, members: { ...s.members, [m.id]: { ...m, revoked_at: e.at } } } : s
    }
    case KIND.projectCreated:
      return { ...s, projects: { ...s.projects, [p.id]: { id: p.id, key: p.key, name: p.name, next_number: 1, created_at: e.at } } }
    case KIND.projectUpdated: {
      const pr = s.projects[p.id]
      return pr && p.name ? { ...s, projects: { ...s.projects, [pr.id]: { ...pr, name: p.name.to } } } : s
    }
    case KIND.projectDeleted:
      return projectDeleted(s, p.id)
    case KIND.epicCreated:
      return { ...s, epics: { ...s.epics, [p.id]: { id: p.id, project_id: p.project_id, name: p.name, description: p.description ?? '', created_at: e.at } } }
    case KIND.epicUpdated: {
      const ep = s.epics[p.id]
      if (!ep) return s
      return { ...s, epics: { ...s.epics, [ep.id]: { ...ep, name: p.name?.to ?? ep.name, description: p.description?.to ?? ep.description } } }
    }
    case KIND.epicDeleted: {
      const { [p.id]: _gone, ...epics } = s.epics
      return { ...s, epics }
    }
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
    case KIND.issueClaimed:
    case KIND.issueReleased:
      return onClaim(s, e)
    case KIND.issueUpdated:
    case KIND.commentCreated:
    case KIND.issuePaused:
    case KIND.issueResumed:
    case KIND.requestCreated:
    case KIND.requestAnswered:
    case KIND.requestResolved:
      return onIssue(s, e)
    default:
      return s
  }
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
    labels: p.labels ?? [],
    rank: p.rank,
    creator_id: e.actor,
    created_at: e.at,
    updated_at: e.at,
    paused_by: null,
    paused_at: null,
    claim: null,
  }
  const project = s.projects[issue.project_id]
  const projects = project ? { ...s.projects, [project.id]: { ...project, next_number: Math.max(project.next_number, issue.number + 1) } } : s.projects
  return withHistory({ ...s, projects, issues: { ...s.issues, [key]: issue } }, key, e)
}

/** The project goes with its epics, issues, their requests and their history. */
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
    issues: keep(s.issues, (i) => i.project_id === id),
    requests: keep(s.requests, (r) => gone.has(r.issue_key)),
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
  return { ...s, issues, requests, history }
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
      ? { member: p.member, session: p.session, label: p.label ?? null, expires_at: p.expires_at, renewed_at: e.at }
      : null
  return withHistory({ ...s, issues: { ...s.issues, [key]: { ...issue, claim } } }, key, e)
}

/** Events that belong to an issue's history and move its `updated_at`. */
function onIssue(s: Replica, e: LogEvent): Replica {
  const key = e.issue_key
  const issue = key ? s.issues[key] : undefined
  if (!key || !issue) return s
  const p = e.payload ?? {}
  let next: Issue = { ...issue, updated_at: e.at }
  let requests = s.requests
  switch (e.kind) {
    case KIND.issueUpdated:
      if (p.title) next.title = p.title.to
      if (p.description) next.description = p.description.to
      if (p.status) next.status = p.status.to
      // Done and Canceled end a claim. The server's `issue.released` follows; this shows it at once.
      if (p.status && CLOSED.includes(p.status.to)) next.claim = null
      if (p.assignee) next.assignee_id = p.assignee.to
      if (p.epic) next.epic_id = p.epic.to
      if (p.labels) next.labels = p.labels.to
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
        [p.id]: { id: p.id, issue_key: key, from: e.actor, to: p.to, type: p.type, title: p.title, body: p.body ?? '', options: p.options ?? [], state: 'pending', answer: null, created_at: e.at },
      }
      break
    case KIND.requestAnswered: {
      const r = requests[p.id]
      if (r) requests = { ...requests, [r.id]: { ...r, state: 'answered', answer: toAnswer(p, e) } }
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
            : { ...r, state: 'answered', answer: { ...toAnswer(p, e), via: 'elsewhere', where: p.where } },
      }
      break
    }
  }
  return withHistory({ ...s, requests, issues: { ...s.issues, [key]: next } }, key, e)
}

function toAnswer(p: Record<string, unknown>, e: LogEvent): Answer {
  const a = (p.answer ?? p) as Partial<Answer>
  return { kind: a.kind!, request_type: (p.request_type ?? a.request_type) as Answer['request_type'], label: (p.label ?? a.label) as string | undefined, index: a.index, text: a.text, note: a.note, at: e.at, by: e.actor }
}

const bySeq = (a: LogEvent, b: LogEvent) => a.seq - b.seq

function withHistory(s: Replica, key: string, e: LogEvent): Replica {
  const list = s.history[key] ?? []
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
