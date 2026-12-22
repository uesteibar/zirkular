import type { Workspace } from '../api'
import { OWNER } from './roles'

/** The workspaces a project of the one on screen can go to: only an owner of both moves it. */
export function transferTargets(list: Workspace[], open: string | null): Workspace[] {
  const owned = list.filter((w) => w.role === OWNER)
  return owned.some((w) => w.id === open) ? owned.filter((w) => w.id !== open) : []
}
