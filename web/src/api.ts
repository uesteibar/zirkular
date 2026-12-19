import type { AgentAccess, AgentRequest, Answer, Epic, Issue, LogEvent, Member, Project, Snapshot, Status } from './replica/types'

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

async function request<T>(path: string, init?: RequestInit & { json?: unknown; quiet401?: boolean }): Promise<T> {
  const { json, quiet401, ...rest } = init ?? {}
  const res = await fetch(path, {
    ...rest,
    headers: { 'Content-Type': 'application/json' },
    body: json === undefined ? rest.body : JSON.stringify(json),
  })
  if (!res.ok) {
    const body = (await res.json().catch(() => null)) as { error?: { code: string; message: string } } | null
    if (res.status === 401 && !quiet401) onUnauthenticated?.()
    throw new ApiError(res.status, body?.error?.code ?? 'unknown', body?.error?.message ?? res.statusText)
  }
  return res.status === 204 ? (undefined as T) : ((await res.json()) as T)
}

const post = <T>(path: string, json?: unknown) => request<T>(path, { method: 'POST', json: json ?? {} })
const patch = <T>(path: string, json: unknown) => request<T>(path, { method: 'PATCH', json })

/** Every write answers with the events it appended. */
export type Written = { events: LogEvent[] }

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
  /** A day, `YYYY-MM-DD`; null clears it. */
  due_date?: string | null
  labels?: string[]
  /** Links to add and to remove, by URL. */
  pull_requests?: { add?: string[]; remove?: string[] }
  add_links?: LinkArg[]
  remove_links?: LinkArg[]
  /** With a Done or Canceled `status`: close the open sub-issues the caller may move. */
  close_sub_issues?: boolean
}

/** The body of `POST /api/issues`. */
export type NewIssue = {
  project_id: string
  title: string
  description?: string
  status?: Status
  assignee_id?: string | null
  epic_id?: string | null
  labels?: string[]
}

export type MoveBody = { status?: Status; before?: string; after?: string }

export type AnswerBody = { kind: Answer['kind']; index?: number; text?: string; note?: string }

export type InviteInfo = {
  valid: boolean
  reason?: string
  invited_by?: { id: string; name: string } | string | null
  expires_at?: number
}

export const api = {
  me: () => request<Member>('/api/me', { quiet401: true }),
  version: () => request<{ version: string; sha: string; built_at: string }>('/api/version', { quiet401: true }),
  login: (email: string, password: string) =>
    request<Member>('/api/login', { method: 'POST', json: { email, password }, quiet401: true }),
  logout: () => request<void>('/api/logout', { method: 'POST' }),

  snapshot: () => request<Snapshot>('/api/snapshot'),
  issue: (key: string) =>
    request<{ requests: AgentRequest[]; history: LogEvent[] }>(`/api/issues/${encodeURIComponent(key)}`),

  createProject: (body: { name: string; key: string }) => post<Written & { project: Project }>('/api/projects', body),
  renameProject: (id: string, name: string) => patch<Written>(`/api/projects/${encodeURIComponent(id)}`, { name }),
  /** Humans choose the agents of a shared project; only its owner those of a personal one. */
  updateProjectAgents: (id: string, body: AgentsBody) =>
    patch<Written>(`/api/projects/${encodeURIComponent(id)}`, body),
  /** 204: nothing comes back. Everyone learns of it from the log. */
  deleteProject: (id: string) => request<void>(`/api/projects/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  /** Undo a delete within ten minutes: the project comes back with its epics and issues. */
  restoreProject: (id: string) => post<Written>(`/api/projects/${encodeURIComponent(id)}/restore`),
  createEpic: (projectId: string, body: { name: string; description?: string }) =>
    post<Written & { epic: Epic }>(`/api/projects/${encodeURIComponent(projectId)}/epics`, body),
  updateEpic: (id: string, body: { name?: string; description?: string; archived?: boolean }) => patch<Written>(`/api/epics/${encodeURIComponent(id)}`, body),
  /** 204: nothing comes back. Everyone learns of it from the log. */
  deleteEpic: (id: string) => request<void>(`/api/epics/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  restoreEpic: (id: string) => post<Written>(`/api/epics/${encodeURIComponent(id)}/restore`),
  /** `keepalive` lets the write finish while the page is closing. */
  updateIssue: (key: string, changes: IssuePatch, opts?: { keepalive?: boolean }) =>
    request<Written>(`/api/issues/${encodeURIComponent(key)}`, { method: 'PATCH', json: changes, keepalive: opts?.keepalive }),
  createIssue: (body: NewIssue) => post<Written & { issue: Issue }>('/api/issues', body),
  moveIssue: (key: string, body: MoveBody) => post<Written>(`/api/issues/${encodeURIComponent(key)}/move`, body),
  createLabel: (name: string) => post<Written>('/api/labels', { name }),
  comment: (key: string, body: string) => post<Written>(`/api/issues/${encodeURIComponent(key)}/comments`, { body }),
  /** 204: nothing comes back. Everyone learns of it from the log. */
  deleteIssue: (key: string) => request<void>(`/api/issues/${encodeURIComponent(key)}`, { method: 'DELETE' }),
  restoreIssue: (key: string) => post<Written & { issue: Issue }>(`/api/issues/${encodeURIComponent(key)}/restore`),
  pause: (key: string) => post<Written>(`/api/issues/${encodeURIComponent(key)}/pause`),
  resume: (key: string) => post<Written>(`/api/issues/${encodeURIComponent(key)}/resume`),
  /** Humans release any claim. Claiming is for agents, through MCP or REST. */
  releaseClaim: (key: string) => request<Written>(`/api/issues/${encodeURIComponent(key)}/claim`, { method: 'DELETE' }),

  answer: (id: string, body: AnswerBody) => post<Written>(`/api/requests/${encodeURIComponent(id)}/answer`, body),
  /** The human who answered takes it back, within ten minutes. */
  reopenRequest: (id: string) => post<Written>(`/api/requests/${encodeURIComponent(id)}/reopen`),

  createInvite: () => post<{ url: string; code: string; expires_at: number }>('/api/invites'),
  invite: (code: string) => request<InviteInfo>(`/api/invites/${encodeURIComponent(code)}`, { quiet401: true }),
  acceptInvite: (code: string, body: { name: string; email: string; password: string }) =>
    request<Member>(`/api/invites/${encodeURIComponent(code)}/accept`, { method: 'POST', json: body, quiet401: true }),
  createConnectCode: () => post<{ code: string; expires_at: number }>('/api/connect-codes'),
  revokeMember: (id: string) => post<Written>(`/api/members/${encodeURIComponent(id)}/revoke`),
}
