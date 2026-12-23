import type { Replica } from './types'

export type LeftBehind = { /** Issues that lose their assignee. */ assigned: number; /** Open requests that are withdrawn. */ requests: number }

/** What a project loses when it goes to a workspace that only `there` are in. */
export function leftBehind(view: Replica, projectId: string, there: readonly string[]): LeftBehind {
  const known = new Set(there)
  const inProject = (key: string) => view.issues[key]?.project_id === projectId
  return {
    assigned: Object.values(view.issues).filter((i) => i.project_id === projectId && i.assignee_id && !known.has(i.assignee_id)).length,
    requests: Object.values(view.requests).filter((r) => r.state === 'pending' && inProject(r.issue_key) && !(known.has(r.from) && known.has(r.to))).length,
  }
}
