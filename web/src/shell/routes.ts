/** Every path in the app, in one place. */
export const path = {
  inbox: (id?: string) => (id ? `/inbox/${id}` : '/inbox'),
  my: '/my',
  all: '/all',
  projects: '/projects',
  project: (id: string, epicId?: string | null) => (epicId ? `/project/${id}/epic/${epicId}` : `/project/${id}`),
  archivedEpics: (id: string) => `/project/${id}/archived`,
  issue: (key: string) => `/issue/${key}`,
  members: '/members',
  member: (id: string) => `/member/${id}`,
  invite: (code: string) => `/invite/${code}`,
} as const
