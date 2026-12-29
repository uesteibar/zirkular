import { newId } from './newId'
import { currentWorkspace, workspaceLeft } from './shell/workspace'
import { hushToasts } from './ui/toast'
import type { InboxMark, InboxRow } from './views/inbox/rows'
import type { PulseAnswer } from './views/pulse/pulse'
import type { AgentAccess, AgentRequest, AnswerDraft, Complexity, Epic, Issue, IssueFile, IssueLink, LogEvent, Member, Project, RecurrenceRead, RuleKind, Snapshot, Status, View, ViewDisplay } from './replica/types'
import { fileUrl } from './replica/files'

export type { Member }

/** The server's `{error: {code, message}}` shape. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
  ) {
    super(message)
  }
}

let onUnauthenticated: (() => void) | null = null
/** Called when a request that needed a session gets a 401, so the app can show the login. */
export function setUnauthenticatedHandler(fn: (() => void) | null) {
  onUnauthenticated = fn
}

/** The words of the Android app (`OFFLINE_WRITE_REASON`), for a write that did not reach the server. */
export const OFFLINE_WRITE_REASON = "You're offline. Reconnect to make changes."
export const SERVER_UNREACHABLE = 'The server cannot be reached.'
/** The same news inside a toast that goes on to say the text is kept. */
export const OFFLINE_CLAUSE = "You're offline"
/** No network, or a proxy without its server behind it: nothing the server said. */
export const UNREACHABLE = 'unreachable'
/** What a proxy answers for a server that is away. */
const GATEWAY: readonly number[] = [502, 503, 504]

export const isUnreachable = (e: unknown) => e instanceof ApiError && e.code === UNREACHABLE

const unreachable = (method = 'GET', status = 0) => new ApiError(status, UNREACHABLE, method === 'GET' ? SERVER_UNREACHABLE : OFFLINE_WRITE_REASON)

const IDEMPOTENCY_KEY = 'Idempotency-Key'

/** What one release brought. `fixes`: a bunch of bug fixes too. */
export type Release = { version: string; date: string; changes: { title: string; text: string }[]; fixes: boolean }

/** A newer release than the server runs, and how to get it. `releases`: the newer ones, empty when their list is not known. */
export type UpdateNotice = { current: string; newest: string; notes: string | null; command: string; releases: Release[] }

/** `bodiless`: a write an older server answers with a bare 200, which is as good as a 204. */
async function request<T>(path: string, init?: RequestInit & { json?: unknown; quiet401?: boolean; bodiless?: boolean }): Promise<T> {
  const { json, quiet401, bodiless, ...rest } = init ?? {}
  // `fetch` rejects with a TypeError when the network fails, and so does reading the body. A cancelled request is not one.
  const lost = (e: unknown) => {
    throw e instanceof TypeError ? unreachable(rest.method) : e
  }
  const left = workspaceLeft()
  try {
    const res = await fetch(path, {
      ...rest,
      headers: { ...(json === undefined ? {} : { 'Content-Type': 'application/json' }), ...rest.headers },
      body: json === undefined ? rest.body : JSON.stringify(json),
    }).catch(lost)
    if (!res.ok) {
      const body = (await res.json().catch(() => null)) as { error?: { code: string; message: string } } | null
      if (res.status === 401 && !quiet401) onUnauthenticated?.()
      if (!body?.error && GATEWAY.includes(res.status)) throw unreachable(rest.method, res.status)
      throw new ApiError(res.status, body?.error?.code ?? 'unknown', body?.error?.message ?? res.statusText)
    }
    if (res.status === 204) return undefined as T
    return (bodiless ? await res.json().catch(() => undefined) : await res.json().catch(lost)) as T
  } finally {
    // Decided as the answer arrives: a toast after the caller's own navigation is still said.
    if (left()) hushToasts()
  }
}

const post = <T>(path: string, json?: unknown, headers?: Record<string, string>) => request<T>(path, { method: 'POST', json: json ?? {}, headers })
/** The header that makes a resend of one create write nothing (law 40). */
const keyed = (key: string) => ({ [IDEMPOTENCY_KEY]: key })
const patch = <T>(path: string, json: unknown) => request<T>(path, { method: 'PATCH', json })

/**
 * `path` with the workspace on screen: a key can be in two of them, and a new thing goes into one. Always said, also by a
 * person in one workspace, so that a second one changes nothing. A route that takes an id leaves it out: the id decides.
 */
function here(path: string): string {
  const slug = currentWorkspace()
  return slug ? `${path}${path.includes('?') ? '&' : '?'}workspace=${encodeURIComponent(slug)}` : path
}

const issuePath = (key: string, rest = '') => here(`/api/issues/${encodeURIComponent(key)}${rest}`)

/** Every write answers with the events it appended. */
export type Written = { events: LogEvent[] }
/** A write on an issue, a project or an epic answers that too, as it is now. */
type IssueWritten = Written & { issue?: Issue }
type ProjectWritten = Written & { project?: Project }
export type ViewBody = Pick<View, 'name' | 'filters' | 'display'>
/** `before` and `after` name another view of the project: this one lands right beside it. */
export type ViewPatch = Partial<Pick<View, 'name' | 'filters'>> & { display?: Partial<ViewDisplay>; before?: string; after?: string }
type EpicWritten = Written & { epic?: Epic }

/** How far an upload is, from 0 to 1, as the browser reports the bytes it sent. */
export type UploadOptions = { onProgress?: (fraction: number) => void; signal?: AbortSignal; idempotencyKey?: string }

const ABORTED = 'aborted'

/** An upload was cancelled on purpose (the person left, or took the file back): not a failure to tell about. */
export const isAborted = (e: unknown) => e instanceof ApiError && e.code === ABORTED

/**
 * The raw bytes of one file, with progress. `fetch` cannot report how much of a body went out, so this is an XHR.
 * A `File` is sent as it is, never read into memory.
 */
function upload<T>(path: string, file: File, { onProgress, signal, idempotencyKey }: UploadOptions): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('POST', path)
    xhr.setRequestHeader('Content-Type', file.type || 'application/octet-stream')
    if (idempotencyKey) xhr.setRequestHeader(IDEMPOTENCY_KEY, idempotencyKey)
    xhr.upload.onprogress = (e) => e.lengthComputable && onProgress?.(e.loaded / e.total)
    xhr.onerror = () => reject(unreachable('POST'))
    xhr.onabort = () => reject(new ApiError(0, ABORTED, 'Upload cancelled'))
    xhr.onload = () => {
      let body: unknown = null
      try {
        body = JSON.parse(xhr.responseText)
      } catch {
        // An error page from a proxy has no JSON: the status line says what it can.
      }
      if (xhr.status >= 200 && xhr.status < 300) return resolve(body as T)
      if (xhr.status === 401) onUnauthenticated?.()
      const error = (body as { error?: { code: string; message: string } } | null)?.error
      if (!error && GATEWAY.includes(xhr.status)) return reject(unreachable('POST', xhr.status))
      reject(new ApiError(xhr.status, error?.code ?? 'unknown', error?.message ?? (xhr.statusText || `The upload failed (${xhr.status})`)))
    }
    if (signal?.aborted) return reject(new ApiError(0, ABORTED, 'Upload cancelled'))
    signal?.addEventListener('abort', () => xhr.abort(), { once: true })
    xhr.send(file)
  })
}

/** What the other issue is to the one being updated: the server's `relation` of a link to add or remove. */
export type LinkRelation = 'blocks' | 'blocked_by' | 'relates' | 'duplicate_of' | 'parent' | 'sub_issue'
export type LinkArg = { relation: LinkRelation; key: string }

/**
 * Who can use a project. `agent_access: all` drops the list; `selected` takes `agents` whole. `invite` and `remove`
 * change one agent each, and `remove` from an open project keeps every other agent in.
 */
export type AgentsBody = { agent_access?: AgentAccess; agents?: string[]; invite?: string[]; remove?: string[] }

export type IssuePatch = {
  title?: string
  description?: string
  status?: Status
  assignee_id?: string | null
  epic_id?: string | null
  /** A day, `YYYY-MM-DD`; null clears it, and the time with it. */
  due_date?: string | null
  /** `HH:MM` on that day; null leaves only the day. */
  due_time?: string | null
  /** The IANA zone the time is meant in. */
  due_tz?: string
  /** `trivial`, `mid` or `deep`; null clears it. */
  complexity?: Complexity | null
  /** Labels to put on and to take off, by name: the others stay. */
  add_labels?: string[]
  remove_labels?: string[]
  /** Links to add and to remove, by URL. */
  pull_requests?: { add?: string[]; remove?: string[] }
  add_links?: LinkArg[]
  remove_links?: LinkArg[]
  /** With a Done or Canceled `status`: close the open sub-issues the caller may move. */
  close_sub_issues?: boolean
  /** With a move into Waiting: what is awaited, and from whom. The server posts it as a comment. */
  note?: string
}

/** The body of `POST /api/issues`. */
export type NewIssue = {
  project_id: string
  title: string
  description?: string
  status?: Status
  /** With the status `waiting`, which needs it: what the issue waits for, and from whom. */
  note?: string
  assignee_id?: string | null
  epic_id?: string | null
  complexity?: Complexity | null
  labels?: string[]
  /** `YYYY-MM-DD`, alone or with `due_time` (`HH:MM`) and its zone. */
  due_date?: string | null
  due_time?: string | null
  due_tz?: string
  /** Ids of the uploader's own files that wait for an issue (`POST /api/files`): they become the issue's files. */
  files?: string[]
}

/** What `POST /api/recurrences/preview` reads of a rule: stored nowhere. `next` holds the next 5 periods (ms). */
export type RecurrencePreview = { rule: string; rule_kind: RuleKind; sentence: string; tz: string; next: number[] }

/** The template fields of a recurrence, as a write sends them. */
type TemplateBody = {
  title?: string
  description?: string
  labels?: string[]
  assignee_id?: string | null
  epic_id?: string | null
  complexity?: Complexity | null
}

/** The body of `POST /api/projects/{id}/recurrences`. `from_issue`: an issue of the project that becomes the first copy. */
export type NewRecurrence = TemplateBody & { text: string; tz?: string; starts_at?: number; from_issue?: string }

/** The body of `PATCH /api/recurrences/{id}`: only what is sent changes. */
export type RecurrencePatch = TemplateBody & { text?: string; tz?: string; starts_at?: number; paused?: boolean }

/** A copy as `GET /api/recurrences/{id}` lists it, newest first. */
export type RecurrenceCopy = { key: string; title: string; status: Status; due_date: string | null; occurrence_at: number | null }

/** A period not created yet. `day` is its day in the recurrence's zone: the due date its copy will get. */
export type Occurrence = { recurrence_id: string; project_id: string; at: number; day: string; title: string; assignee_id: string | null; queued: boolean }

type RecurrenceWritten = Written & { recurrence: RecurrenceRead }

/** A recurrence write answers the recurrence; the events it wrote may come with it, or only through the log. */
const withEvents = (r: Partial<Written> & { recurrence: RecurrenceRead }): RecurrenceWritten => ({ ...r, events: r.events ?? [] })

export type MoveBody = { status?: Status; before?: string; after?: string; note?: string }

/** What a move to another project takes and what it leaves behind (law 37). Every `key` in `removed` is an old one. */
export type MoveOutcome = {
  /** The issue named first, then its sub-issues. In a preview, `to` is the key each would get now. */
  issues: { from: string; to: string; title: string }[]
  removed: {
    epics: { key: string; id: string; name: string }[]
    links: IssueLink[]
    assignees: { key: string; member: string }[]
    requests: { key: string; id: string; to: string; title: string }[]
  }
}

export type InviteInfo = {
  valid: boolean
  reason?: string
  invited_by?: { id: string; name: string } | string | null
  expires_at?: number
  /** Where it lets in to, while it is valid. */
  workspace?: { slug: string; name: string }
}

/** A phone a human signed in (`zkd_` token). `current` is true only for the device making the request, never for a browser. */
export type Device = {
  id: string
  name: string
  platform: string
  created_at: number
  last_used_at: number
  current: boolean
}

/** Quiet hours: pushes wait from `from` to `to` (`HH:MM`, 24 h, in `tz`), and all weekend when `weekend` is on. */
export type QuietHours = { enabled: boolean; from: string; to: string; weekend: boolean; tz: string }

/** A human's push settings: the same on every device. */
/** `due`: the reminders at an issue's due time. A server from before them sends none, which reads as on. */
export type Notifications = { requests: boolean; mentions: boolean; replies: boolean; due?: boolean; quiet: QuietHours }

/** Any subset of the settings, nested `quiet` keys included. */
export type NotificationsPatch = Partial<Omit<Notifications, 'quiet'>> & { quiet?: Partial<QuietHours> }

/** What a browser's push subscription gives the server. */
export type BrowserSubscription = { endpoint: string; p256dh: string; auth: string; name: string }

/** A one-time code a phone redeems; `url` is what the QR carries. */
export type PairingCode = { code: string; expires_at: number; url: string }

export type WorkspaceRole = 'owner' | 'member'

/** A workspace of the caller's. `owners` are member ids: every other human in it is a plain member. */
export type Workspace = { id: string; slug: string; name: string; role: WorkspaceRole; owners: string[]; avatar_image?: string }

/** How much waits for the caller in one workspace: unread Inbox rows and pending requests. */
export type WorkspaceWaiting = { slug: string; name: string; role: WorkspaceRole; unread: number; pending: number }

/** Who is signed in. `workspaces` is oldest first. */
export type Me = Member & { workspaces?: Workspace[] }

/** The answer to a sign-up or an accepted invite: `workspace` is the slug of the one to open. */
export type Landed = Me & { workspace: string }

export type NewAccount = { name: string; email: string; password: string }

const workspacePath = (slug: string, rest = '') => `/api/workspaces/${encodeURIComponent(slug)}${rest}`

/** The files that creates going out name, and how many creates name each. */
const named = new Map<string, number>()

/**
 * A create that names `files` is on its way: they are not to be deleted, or the server refuses it. Call the result only
 * when the create was refused. Otherwise it made its issue, or may yet: a file left over expires on the server.
 */
export function nameFiles(files: string[]): () => void {
  for (const id of files) named.set(id, (named.get(id) ?? 0) + 1)
  return () => {
    for (const id of files) {
      const others = named.get(id)! - 1
      if (others) named.set(id, others)
      else named.delete(id)
    }
  }
}

export const api = {
  me: () => request<Me>('/api/me', { quiet401: true }),
  update: () => request<UpdateNotice | null>('/api/update', { quiet401: true }),
  changelog: () => request<{ releases: Release[] }>('/api/changelog', { quiet401: true }),
  version: () => request<{ version: string; sha: string; built_at: string }>('/api/version', { quiet401: true }),
  login: (email: string, password: string) =>
    request<Me>('/api/login', { method: 'POST', json: { email, password }, quiet401: true }),
  logout: () => request<void>('/api/logout', { method: 'POST' }),

  snapshot: () => request<Snapshot>(here('/api/snapshot')),
  /** My Inbox, newest first. Human-only: never in the snapshot, and no one else's stream carries my marks. */
  inbox: () => request<{ rows: InboxRow[] }>(here('/api/me/inbox')),
  /** Sets read and archive marks on several issues in one event; answers the whole Inbox after it. */
  markInbox: (marks: InboxMark[]) => post<{ rows: InboxRow[] } & Written>(here('/api/me/inbox/marks'), { marks }),
  issue: (key: string) =>
    request<{ requests: AgentRequest[]; history: LogEvent[] }>(issuePath(key)),

  createProject: (body: { name: string; key: string }) => post<Written & { project: Project }>(here('/api/projects'), body),
  renameProject: (id: string, name: string) => patch<ProjectWritten>(`/api/projects/${encodeURIComponent(id)}`, { name }),
  /** One of the project icons; empty puts the default back. A personal project refuses it. */
  setProjectIcon: (id: string, icon: string) => patch<ProjectWritten>(`/api/projects/${encodeURIComponent(id)}`, { icon }),
  /** Humans choose the agents of a shared project; only its owner those of a personal one. */
  updateProjectAgents: (id: string, body: AgentsBody) =>
    patch<ProjectWritten>(`/api/projects/${encodeURIComponent(id)}`, body),
  /** 204: nothing comes back. Everyone learns of it from the log. */
  deleteProject: (id: string) => request<void>(`/api/projects/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  /** Undo a delete within ten minutes: the project comes back with its epics and issues. */
  restoreProject: (id: string) => post<Written>(`/api/projects/${encodeURIComponent(id)}/restore`),
  /** These creates and `uploadFile` always carry a key: one of their own, unless the caller keeps one for its text. */
  createEpic: (projectId: string, body: { name: string; description?: string }, key = newId()) =>
    post<Written & { epic: Epic }>(`/api/projects/${encodeURIComponent(projectId)}/epics`, body, keyed(key)),
  updateEpic: (id: string, body: { name?: string; description?: string; archived?: boolean }) => patch<EpicWritten>(`/api/epics/${encodeURIComponent(id)}`, body),
  /** 204: nothing comes back. Everyone learns of it from the log. */
  deleteEpic: (id: string) => request<void>(`/api/epics/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  restoreEpic: (id: string) => post<Written>(`/api/epics/${encodeURIComponent(id)}/restore`),
  createView: (projectId: string, body: ViewBody, key = newId()) =>
    post<Written & { view: View }>(`/api/projects/${encodeURIComponent(projectId)}/views`, body, keyed(key)),
  /** `filters` replaces the whole list; `display` changes only the keys it carries. */
  updateView: (id: string, body: ViewPatch) => patch<Written & { view?: View }>(`/api/views/${encodeURIComponent(id)}`, body),
  /** 204: nothing comes back. Everyone learns of it from the log. */
  deleteView: (id: string) => request<void>(`/api/views/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  restoreView: (id: string) => post<Written>(`/api/views/${encodeURIComponent(id)}/restore`),
  /** Reads a rule without storing it; a rule it cannot read answers 400 with what works. */
  previewRecurrence: (body: { text: string; tz?: string; starts_at?: number }, signal?: AbortSignal) =>
    request<RecurrencePreview>('/api/recurrences/preview', { method: 'POST', json: body, signal }),
  recurrences: (projectId: string) => request<{ recurrences: RecurrenceRead[] }>(`/api/projects/${encodeURIComponent(projectId)}/recurrences`),
  recurrence: (id: string) => request<{ recurrence: RecurrenceRead; copies: RecurrenceCopy[] }>(`/api/recurrences/${encodeURIComponent(id)}`),
  createRecurrence: (projectId: string, body: NewRecurrence, key = newId()) =>
    post<Partial<Written> & { recurrence: RecurrenceRead }>(here(`/api/projects/${encodeURIComponent(projectId)}/recurrences`), body, keyed(key)).then(withEvents),
  /** `keepalive` lets a typed title or description finish saving while the page is closing. */
  updateRecurrence: (id: string, body: RecurrencePatch, opts?: { keepalive?: boolean }) =>
    request<Partial<Written> & { recurrence: RecurrenceRead }>(`/api/recurrences/${encodeURIComponent(id)}`, { method: 'PATCH', json: body, keepalive: opts?.keepalive }).then(withEvents),
  deleteRecurrence: (id: string) => request<Written | void>(`/api/recurrences/${encodeURIComponent(id)}`, { method: 'DELETE', bodiless: true }),
  restoreRecurrence: (id: string) => post<Partial<Written> & { recurrence: RecurrenceRead }>(`/api/recurrences/${encodeURIComponent(id)}/restore`).then(withEvents),
  /** The periods not created yet between two days, inclusive, at most 62 days apart. */
  occurrences: (from: string, to: string, projectId?: string) =>
    request<{ occurrences: Occurrence[] }>(here(`/api/occurrences?${new URLSearchParams({ from, to, ...(projectId ? { project: projectId } : {}) })}`)),
  pulse: (query: Record<string, string>) => request<PulseAnswer>(here(`/api/pulse?${new URLSearchParams(query)}`)),
  /** `keepalive` lets the write finish while the page is closing. */
  updateIssue: (key: string, changes: IssuePatch, opts?: { keepalive?: boolean }) =>
    request<IssueWritten>(issuePath(key), { method: 'PATCH', json: changes, keepalive: opts?.keepalive }),
  createIssue: (body: NewIssue, key = newId()) => post<Written & { issue: Issue }>(here('/api/issues'), body, keyed(key)),
  moveIssue: (key: string, body: MoveBody) => post<IssueWritten>(issuePath(key, '/move'), body),
  /** Writes nothing: what `moveToProject` would take and leave behind now. */
  movePreview: (key: string, project: string) => request<MoveOutcome>(issuePath(key, `/move?${new URLSearchParams({ project })}`)),
  /** The issue gets a new key in `project`, with its sub-issues. `restoreIssue` of the old key takes it back. */
  moveToProject: (key: string, project: string) => post<Written & { issue: Issue; moved: MoveOutcome }>(issuePath(key, '/move'), { project }),
  /** Everyone edits only their own profile. `avatar_image`: a `data:` URI sets the picture, `null` removes it. */
  updateMember: (id: string, body: { avatar_image: string | null }) => patch<Written & { member?: Member }>(`/api/members/${encodeURIComponent(id)}`, body),
  createLabel: (name: string) => post<Written>(here('/api/labels'), { name }),
  /** `attachments`: ids of files already uploaded to this issue, which the comment takes. `replyTo`: the comment it answers. `idempotencyKey`: law 40. */
  comment: (key: string, body: string, attachments?: string[], replyTo?: string, idempotencyKey?: string) =>
    request<Written>(issuePath(key, '/comments'), {
      method: 'POST',
      json: {
        body,
        ...(attachments?.length ? { attachments } : {}),
        ...(replyTo ? { reply_to: replyTo } : {}),
      },
      headers: idempotencyKey ? { [IDEMPOTENCY_KEY]: idempotencyKey } : undefined,
    }),
  uploadFile: (key: string, file: File, opts: UploadOptions = {}) =>
    upload<Written & { file: IssueFile }>(issuePath(key, `/files?name=${encodeURIComponent(file.name)}`), file, { idempotencyKey: newId(), ...opts }),
  /** A file for an issue not made yet: only its uploader can read or delete it, and `createIssue` takes it with `files`. */
  uploadPendingFile: (file: File, opts: UploadOptions = {}) =>
    upload<Written & { file: IssueFile }>(here(`/api/files?name=${encodeURIComponent(file.name)}`), file, opts),
  /** 204. For a file in the log everyone learns of it from there; one still waiting for an issue is simply gone. */
  /**
   * The only DELETE of a file. It sends nothing for one a create names (`nameFiles`), unless it is `attached`: taken off
   * the issue that has it.
   */
  removeFile: (id: string, { attached, ...opts }: { quiet401?: boolean; attached?: boolean } = {}) =>
    !attached && named.has(id) ? Promise.resolve() : request<void>(`/api/files/${encodeURIComponent(id)}`, { ...opts, method: 'DELETE' }),
  /** Whether the server says there is no such file for me. Offline, or a server that fails, does not say that. */
  fileGone: (id: string) =>
    fetch(fileUrl(id), { method: 'HEAD', cache: 'no-store' }).then(
      (r) => r.status === 404,
      () => false,
    ),
  restoreFile: (id: string) => post<Written & { file: IssueFile }>(`/api/files/${encodeURIComponent(id)}/restore`),
  /** 204: nothing comes back. Everyone learns of it from the log. */
  deleteIssue: (key: string) => request<void>(issuePath(key), { method: 'DELETE' }),
  restoreIssue: (key: string) => post<Written & { issue: Issue }>(issuePath(key, '/restore')),
  pause: (key: string) => post<IssueWritten>(issuePath(key, '/pause')),
  resume: (key: string) => post<IssueWritten>(issuePath(key, '/resume')),
  /** Humans release any claim. Claiming is for agents, through MCP or REST. */
  releaseClaim: (key: string) => request<IssueWritten>(issuePath(key, '/claim'), { method: 'DELETE' }),

  /** A short-lived URL that shows one HTML demo in a sandboxed frame. */
  demoTicket: (attachment: string) => post<{ url: string; expires_at: number }>(`/api/attachments/${encodeURIComponent(attachment)}/ticket`),
  /**
   * `hold` sends `?hold=1`: the server keeps the answer out of the log for a few seconds, so a reopen in that
   * time leaves no trace. The body is the same as a direct answer's.
   */
  answer: (id: string, body: AnswerDraft, opts?: { hold?: boolean }) =>
    post<Written & { held_until?: number }>(`/api/requests/${encodeURIComponent(id)}/answer${opts?.hold ? '?hold=1' : ''}`, body),
  /** The human who answered takes it back, within ten minutes. */
  reopenRequest: (id: string) => post<Written>(`/api/requests/${encodeURIComponent(id)}/reopen`),

  createInvite: () => post<{ url: string; code: string; expires_at: number }>(here('/api/invites')),
  invite: (code: string) => request<InviteInfo>(`/api/invites/${encodeURIComponent(code)}`, { quiet401: true }),
  /** Without a body, whoever is signed in comes in with the account they have. */
  acceptInvite: (code: string, body?: NewAccount) =>
    request<Landed>(`/api/invites/${encodeURIComponent(code)}/accept`, { method: 'POST', json: body, quiet401: true }),
  /** Whether anyone may make an account here. */
  signupOpen: () => request<{ open: boolean }>('/api/signup', { quiet401: true }).then((r) => r.open),
  signUp: (body: NewAccount) => request<Landed>('/api/signup', { method: 'POST', json: body, quiet401: true }),

  workspaces: () => request<Workspace[]>('/api/workspaces'),
  /** Every workspace of mine with what waits for me there. */
  waiting: () => request<WorkspaceWaiting[]>('/api/me/workspaces'),
  createWorkspace: (body: { name: string; slug: string }) => post<Written & { workspace: Workspace }>('/api/workspaces', body),
  updateWorkspace: (slug: string, body: { name?: string; slug?: string; avatar_image?: string | null }) => patch<Written & { workspace: Workspace }>(workspacePath(slug), body),
  /** 204. Refused while it holds a shared project. */
  deleteWorkspace: (slug: string) => request<void>(workspacePath(slug), { method: 'DELETE' }),
  /** Undo a delete within ten minutes, by an owner of it. */
  restoreWorkspace: (slug: string) => post<Written & { workspace: Workspace }>(workspacePath(slug, '/restore')),
  setWorkspaceRole: (slug: string, id: string, role: WorkspaceRole) =>
    patch<Written & { workspace: Workspace }>(workspacePath(slug, `/members/${encodeURIComponent(id)}`), { role }),
  removeFromWorkspace: (slug: string, id: string) =>
    request<Written>(workspacePath(slug, `/members/${encodeURIComponent(id)}`), { method: 'DELETE' }),
  /** Who a workspace has, and had: whoever left it has a `revoked_at`. */
  membersOf: (slug: string) => request<Member[]>(`/api/members?workspace=${encodeURIComponent(slug)}`),
  /** `to` is a slug. Work of people who are not in that workspace is unassigned. */
  transferProject: (id: string, to: string) => post<Written & { project: Project }>(`/api/projects/${encodeURIComponent(id)}/transfer`, { to }),

  createConnectCode: () => post<{ code: string; expires_at: number }>(here('/api/connect-codes')),
  createPairingCode: () => post<PairingCode>('/api/devices/pairing-codes'),
  devices: () => request<{ devices: Device[] }>('/api/devices').then((r) => r.devices),
  revokeDevice: (id: string) => request<void>(`/api/devices/${encodeURIComponent(id)}`, { method: 'DELETE' }),

  /** The server's public VAPID key (base64url), which a browser subscribes against. */
  pushConfig: () => request<{ vapid_public_key: string }>('/api/push/config'),
  /** Tells the server where to push this browser. Upserts by endpoint; signing out removes it. */
  registerBrowser: (body: BrowserSubscription) => request<unknown>('/api/me/push/browsers', { method: 'PUT', json: body }),
  removeBrowser: (endpoint: string) => request<void>('/api/me/push/browsers', { method: 'DELETE', json: { endpoint } }),
  notifications: () => request<Notifications>('/api/me/notifications'),
  /** Answers the whole settings after the change. */
  updateNotifications: (changes: NotificationsPatch) => patch<Notifications>('/api/me/notifications', changes),
}

/** An attachment's bytes: images go straight into an <img>. */
export const attachmentUrl = (id: string) => `/api/attachments/${encodeURIComponent(id)}`
/** The icon of an app a request names; 404 means none. */
export const appIconUrl = (domain: string) => `/api/apps/${encodeURIComponent(domain)}/icon`
