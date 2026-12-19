import { path } from './routes'

/** On My issues a new issue starts assigned to me; everywhere else it starts unassigned. */
export function defaultAssignee(pathname: string, memberId: string | null | undefined): string | null {
  return pathname === path.my ? memberId ?? null : null
}
