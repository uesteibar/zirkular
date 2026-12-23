import type { Workspace } from '../api'
import type { LeftBehind } from '../replica/leftBehind'
import { OWNER } from './roles'

/** The workspaces a project of the one on screen can go to: only an owner of both moves it. */
export function transferTargets(list: Workspace[], open: string | null): Workspace[] {
  const owned = list.filter((w) => w.role === OWNER)
  return owned.some((w) => w.id === open) ? owned.filter((w) => w.id !== open) : []
}

/** What the move clears, in words. */
export function transferLosses({ assigned, requests }: LeftBehind, target: string): string[] {
  const lines = []
  if (assigned === 1) lines.push(`1 issue is assigned to someone who is not in ${target}; it will be unassigned.`)
  if (assigned > 1) lines.push(`${assigned} issues are assigned to people who are not in ${target}; they will be unassigned.`)
  if (requests === 1) lines.push('1 open request from or to someone who is not there will be withdrawn.')
  if (requests > 1) lines.push(`${requests} open requests from or to people who are not there will be withdrawn.`)
  return lines
}
