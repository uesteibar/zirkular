/** Every path in the app, in one place. */
export const path = {
  decisions: (id?: string) => (id ? `/decisions/${id}` : '/decisions'),
  inbox: (key?: string) => (key ? `/inbox/${key}` : '/inbox'),
  my: '/my',
  all: '/all',
  projects: '/projects',
  project: (id: string, epicId?: string | null) => (epicId ? `/project/${id}/epic/${epicId}` : `/project/${id}`),
  archivedEpics: (id: string) => `/project/${id}/archived`,
  recurring: (id: string) => `/project/${id}/recurring`,
  recurrence: (id: string, recurrenceId: string) => `/project/${id}/recurring/${recurrenceId}`,
  issue: (key: string) => `/issue/${key}`,
  members: '/members',
  member: (id: string) => `/member/${id}`,
  invite: (code: string) => `/invite/${code}`,
} as const

/** An issue key as a link carries it: `ZIR-12`. Request ids (`r_…`) and group ids (`issue:…`) never match. */
const ISSUE_KEY = /^[a-z][a-z0-9]*-\d+$/i

/** Decisions lived at `/inbox/<request or group id>` before the Inbox held issues; such a link goes on to Decisions. */
export const oldInboxRedirect = (id: string): string | null => (ISSUE_KEY.test(id) ? null : path.decisions(id))
