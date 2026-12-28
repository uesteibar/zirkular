export type MemberKind = 'human' | 'agent'

/** How much thought an issue needs, as a person or an agent judged it. `null` until someone does. */
export type Complexity = 'trivial' | 'mid' | 'deep'

export type Status = 'backlog' | 'todo' | 'in_progress' | 'waiting' | 'in_review' | 'done' | 'canceled'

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
  /** Agents only: the member who made its connect code. Absent when nobody knows. */
  connected_by?: string | null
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
  /** A shared project's icon, a name of `PROJECT_ICONS`. Absent: the box. A personal project shows its lock. */
  icon?: string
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

export type FilterField = 'status' | 'assignee' | 'epic' | 'label' | 'due' | 'complexity'
/** One filter of a view: an issue passes `is` when it has any of the values, and `is_not` when it has none. */
export type ViewFilter = { field: FilterField; op: 'is' | 'is_not'; values: string[] }

export type ViewDisplay = {
  layout: 'list' | 'board' | 'daily'
  /** Of List and Board. */
  group: 'none' | 'epic' | 'assignee'
  daily_group: 'status' | 'none'
  done: boolean
  canceled: boolean
  sub_issues: boolean
}

/** A saved view: a name over filters and display settings, the project's own, the same for everyone who sees it. */
export type View = {
  id: string
  project_id: string
  name: string
  /** At most one for each field, in the order they were added. */
  filters: ViewFilter[]
  display: ViewDisplay
  /** Fractional index string: the order of the project's views. */
  rank: string
  maker_id: string
  created_at: number
}

/** Who handles an issue now. `session` is opaque: the server never reads it. `stale` is worked out on the client from `expires_at`. */
export type Claim = {
  member: string
  session: string
  label: string | null
  /** Where a human opens the session. Set by the claimer; the server only stores it. */
  url: string | null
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
  /** A calendar day, `YYYY-MM-DD`. With a `due_time`, the day in `due_tz`. */
  due_date: string | null
  /** `HH:MM` in `due_tz`. These three are all set or all unset. */
  due_time?: string | null
  /** An IANA zone name. */
  due_tz?: string | null
  /** The moment the day, time and zone make (ms). */
  due_at?: number | null
  complexity: Complexity | null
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
  /** Set on a copy: the recurrence that made it. */
  recurrence_id?: string
  /** Set on a copy: the period it stands for (ms). */
  occurrence_at?: number
}

/** How the server stores a rule: English is read into an RRULE; cron stays cron. */
export type RuleKind = 'rrule' | 'cron'

/** The fields each copy of a recurrence gets. */
export type RecurrenceTemplate = {
  title: string
  /** Markdown. */
  description: string
  labels: string[]
  assignee_id: string | null
  epic_id: string | null
  complexity: Complexity | null
}

/** A recurring issue as the replica keeps it: its definition, without what the server computes when it reads. */
export type Recurrence = {
  id: string
  project_id: string
  /** As the member wrote it, kept for editing. */
  text: string
  rule: string
  rule_kind: RuleKind
  /** The rule in plain English, as the server reads it. Clients never build it. */
  sentence: string
  /** An IANA time zone name. */
  tz: string
  starts_at: number
  template: RecurrenceTemplate
  paused: boolean
  maker_id: string
  created_at: number
  updated_at: number
}

/** A recurrence as REST answers it: the definition plus what the server computes at read time. */
export type RecurrenceRead = Recurrence & {
  /** The copy that is not Done or Canceled. */
  open_copy: string | null
  /** The earliest period not created yet; in the past while periods are queued; null once the rule has ended. */
  next_at: number | null
  /** Periods due and not created yet. */
  queued: number
  ended: boolean
}

/** The external app a request is about; its icon is fetched once per domain. */
export type App = { domain: string; name?: string }

export type Pane = { label: string; attachment: string }

export type ChoiceOption = { id: string; label: string; detail?: string; recommended?: boolean }

/** A design to pick: an image or a demo (attachment ids). */
export type VariantOption = ChoiceOption & { image?: string; demo?: string; /** The width the demo was made for. */ frame?: DemoFrame }

export type DemoFrame = 'desktop' | 'phone'

/** Something to read or try. Attachments are ids, served from `/api/attachments/{id}`. */
export type ViewBlock =
  | { type: 'text'; text: string }
  | { type: 'image'; attachment: string; caption?: string }
  | { type: 'compare'; a: Pane; b: Pane; caption?: string }
  | { type: 'demo'; attachment: string; title?: string; frame?: DemoFrame; caption?: string }

/** Something to answer. Every one has an id: the key of its value in the answer. */
export type AnswerBlock =
  | { type: 'choice'; id: string; label?: string; options: ChoiceOption[] }
  | { type: 'multi'; id: string; label?: string; options: ChoiceOption[]; min?: number; max?: number }
  | { type: 'number'; id: string; label?: string; unit?: string; min: number; max: number; step?: number; suggested?: number }
  | { type: 'range'; id: string; label?: string; unit?: string; min: number; max: number; step?: number; suggested?: [number, number] }
  | { type: 'variants'; id: string; label?: string; options: VariantOption[] }
  | { type: 'free_text'; id: string; label?: string; placeholder?: string; optional?: boolean }
  | { type: 'approval'; id: string; label?: string }
  | { type: 'draft'; id: string; label?: string; text: string; format?: 'markdown' | 'email' | 'plain'; meta?: { label: string; value: string }[] }

export type Block = ViewBlock | AnswerBlock

/** One answer block's value, typed like the block. The server fills in labels and `changed`. */
export type BlockValue =
  | { type: 'choice'; option: string; label?: string }
  | { type: 'multi'; options: string[]; labels?: string[] }
  | { type: 'number'; value: number; unit?: string; unit_first?: boolean }
  | { type: 'range'; min: number; max: number; unit?: string; unit_first?: boolean }
  | { type: 'variants'; option: string; label?: string }
  | { type: 'free_text'; text: string }
  | { type: 'approval'; approved: boolean; note?: string }
  | { type: 'draft'; approved: boolean; text?: string; changed?: boolean; note?: string }

/** What an answer says: a value for every answer block, or the human's own words instead. */
export type AnswerDraft = { values?: Record<string, BlockValue>; words?: string }

export type Answer = AnswerDraft & {
  /** `elsewhere`: the asker recorded an answer the human gave outside Zirkular; `by` is the asker. */
  via?: 'elsewhere'
  /** With `via`: where the human answered, in the asker's words. */
  where?: string
  at: number
  by: string
}

/** A request its asker closed without an answer. */
export type Withdrawal = { reason?: string; at: number; by: string }

/** One decision an agent asks a human for: blocks to read, then blocks to answer. */
export type AgentRequest = {
  id: string
  issue_key: string
  from: string
  to: string
  title: string
  app?: App | null
  blocks: Block[]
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
  /** The slug of the workspace it is in, null for one in none. Absent on a local event and from a server without workspaces. */
  workspace?: string | null
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  payload: any
}

/** What a `comment.created` event carries. A reply names the comment it answers and that comment's author. */
export type CommentPayload = {
  id: string
  body: string
  mentions: string[]
  attachments?: string[]
  reply_to?: string
  reply_to_author?: string
}

/** How two issues are linked. `from <kind> to`: `from` blocks `to`; `from` is a sub-issue of `to` (`parent`); `from` is a duplicate of `to`; the two relate. */
export type LinkKind = 'blocks' | 'relates' | 'duplicate_of' | 'parent'
export type IssueLink = { kind: LinkKind; from: string; to: string }

/** `from`'s description (no `comment_id`) or one of its comments names the issue `to`. */
export type Mention = { from: string; to: string; comment_id: string | null; actor: string; at: number }

/**
 * A file attached to an issue, as the log holds it: metadata only. The bytes are fetched by URL when shown and
 * never kept here. `comment_id` is set once a comment has taken the file.
 */
export type IssueFile = {
  id: string
  issue_key: string
  comment_id?: string | null
  name: string
  size: number
  /** Decided by the server from the bytes. */
  type: string
  sha256: string
  by: string
  at: number
}

/** The whole read model at one point of the log. */
export type Replica = {
  /** The seq of the last event applied. */
  seq: number
  members: Record<string, Member>
  projects: Record<string, Project>
  epics: Record<string, Epic>
  /** Saved views, by id. */
  views: Record<string, View>
  labels: string[]
  issues: Record<string, Issue>
  requests: Record<string, AgentRequest>
  links: IssueLink[]
  mentions: Mention[]
  /** Every file on an issue, by id. */
  files: Record<string, IssueFile>
  /** What happened to each issue, oldest first, reorders left out. Filled as issues are opened and as events arrive. */
  history: Record<string, LogEvent[]>
  /** Recurring issues, by id. Those of a deleted project stay until a snapshot; selectors leave them out. */
  recurrences: Record<string, Recurrence>
}

/** What `GET /api/snapshot` answers. */
export type Snapshot = {
  seq: number
  members: Member[]
  projects: Project[]
  epics: Epic[]
  /** Absent from a server that predates saved views. */
  views?: View[]
  labels: string[]
  issues: Issue[]
  requests?: ServerRequest[]
  links?: IssueLink[]
  mentions?: Mention[]
  /** The files on issues. Their `url` and `markdown` are not kept: the replica builds links from the id. */
  files?: IssueFile[]
  /** Absent from a server that predates recurring issues. */
  recurrences?: (Recurrence & Partial<RecurrenceRead>)[]
}

/** A request as the server reads it. */
export type ServerRequest = Omit<AgentRequest, 'answer' | 'blocks'> & { blocks?: Block[]; answer?: Answer | null }

export const EMPTY_REPLICA: Replica = {
  seq: 0,
  members: {},
  projects: {},
  epics: {},
  views: {},
  labels: [],
  issues: {},
  requests: {},
  links: [],
  mentions: [],
  files: {},
  history: {},
  recurrences: {},
}
