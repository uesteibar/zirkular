export type MemberKind = 'human' | 'agent'

export type Status = 'backlog' | 'todo' | 'in_progress' | 'in_review' | 'done' | 'canceled'

export type Member = {
  id: string
  kind: MemberKind
  name: string
  short: string
  /** Humans: initials. Agents: a glyph name. */
  avatar: string
  /** Agents only, and optional: a png, jpeg or webp data URI of its own. The glyph above is the fallback. Absent on a member cached before images. */
  avatar_image?: string | null
  email: string | null
  role: string | null
  created_at: number
  revoked_at: number | null
}

/** Which agents can use a project: every one, or only those it lists. */
export type AgentAccess = 'all' | 'selected'

export type Project = {
  id: string
  key: string
  name: string
  next_number: number
  created_at: number
  /** Set on a personal project: its owner, the only human who can see it. Absent on a shared one. */
  owner_id?: string
  /** Absent on a project cached before agent access: shared ones were open to all, personal ones to their list. */
  agent_access?: AgentAccess
  /** With `selected`: the agents let in, in the order they came. Absent when there are none. */
  agents?: string[]
}

export type Epic = {
  id: string
  project_id: string
  name: string
  description: string
  created_at: number
  /** Hidden from lists and pickers; its issues stay in it. Absent on an epic cached before archiving. */
  archived?: boolean
}

/** Who handles an issue now. `session` is opaque: the server never reads it. `stale` is worked out on the client from `expires_at`. */
export type Claim = {
  member: string
  session: string
  label: string | null
  expires_at: number
  /** When it was claimed or last renewed. */
  renewed_at: number
}

export type Issue = {
  key: string
  project_id: string
  number: number
  epic_id: string | null
  title: string
  /** Markdown. */
  description: string
  status: Status
  assignee_id: string | null
  /** A calendar day, `YYYY-MM-DD`: no time, no zone. */
  due_date: string | null
  labels: string[]
  /** Canonical links, in the order they were linked. */
  pull_requests: string[]
  /** Fractional index string: plain string comparison orders issues inside one status. */
  rank: string
  creator_id: string
  created_at: number
  updated_at: number
  paused_by: string | null
  paused_at: number | null
  claim: Claim | null
}

export type RequestType = 'approval' | 'choice' | 'question'

export type RequestOption = { label: string; recommended?: boolean }

export type AnswerKind = 'approve' | 'reject' | 'choose' | 'other' | 'answer'

export type Answer = {
  kind: AnswerKind
  /** What was asked (absent on answers recorded before it existed). */
  request_type?: 'approval' | 'choice' | 'question'
  /** 0-based index into the request's options, for `choose`. */
  index?: number
  /** The chosen option's text, for `choose`. */
  label?: string
  text?: string
  note?: string
  /** `elsewhere`: the asker recorded an answer the human gave outside Zirkular; `by` is the asker. */
  via?: 'elsewhere'
  /** With `via`: where the human answered, in the asker's words. */
  where?: string
  at: number
  by: string
}

/** A request its asker closed without an answer. */
export type Withdrawal = { reason?: string; at: number; by: string }

export type AgentRequest = {
  id: string
  issue_key: string
  from: string
  to: string
  type: RequestType
  title: string
  body: string
  options: RequestOption[]
  state: 'pending' | 'answered' | 'withdrawn'
  answer: Answer | null
  withdrawal?: Withdrawal | null
  created_at: number
}

/** One row of the append-only log. */
export type LogEvent = {
  seq: number
  at: number
  actor: string
  kind: string
  issue_key: string | null
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  payload: any
}

/** How two issues are linked. `from <kind> to`: `from` blocks `to`; `from` is a sub-issue of `to` (`parent`); `from` is a duplicate of `to`; the two relate. */
export type LinkKind = 'blocks' | 'relates' | 'duplicate_of' | 'parent'
export type IssueLink = { kind: LinkKind; from: string; to: string }

/** `from`'s description (no `comment_id`) or one of its comments names the issue `to`. */
export type Mention = { from: string; to: string; comment_id: string | null; actor: string; at: number }

/** The whole read model at one point of the log. */
export type Replica = {
  /** The seq of the last event applied. */
  seq: number
  members: Record<string, Member>
  projects: Record<string, Project>
  epics: Record<string, Epic>
  labels: string[]
  issues: Record<string, Issue>
  requests: Record<string, AgentRequest>
  links: IssueLink[]
  mentions: Mention[]
  /** What happened to each issue, oldest first, reorders left out. Filled as issues are opened and as events arrive. */
  history: Record<string, LogEvent[]>
}

/** What `GET /api/snapshot` answers. */
export type Snapshot = {
  seq: number
  members: Member[]
  projects: Project[]
  epics: Epic[]
  labels: string[]
  issues: Issue[]
  requests?: ServerRequest[]
  links?: IssueLink[]
  mentions?: Mention[]
}

/** A request as the server reads it. */
export type ServerRequest = {
  id: string
  issue_key: string
  from: string
  to: string
  type: RequestType
  title: string
  body: string
  options?: RequestOption[]
  state: 'pending' | 'answered' | 'withdrawn'
  answer?: Answer | null
  withdrawal?: Withdrawal | null
  created_at: number
}

export const EMPTY_REPLICA: Replica = {
  seq: 0,
  members: {},
  projects: {},
  epics: {},
  labels: [],
  issues: {},
  requests: {},
  links: [],
  mentions: [],
  history: {},
}
