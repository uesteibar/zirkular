import { currentWorkspace, inWorkspace, workspaceLeft } from './workspace'
import { slugNow } from './workspaces'

/**
 * Where one action of the person started, for every request after its first. Keys repeat between workspaces, and a
 * request reads the workspace on screen as it goes out. Take it before the first `await`.
 */
export function startAction() {
  const made = currentWorkspace()
  const left = workspaceLeft()
  return {
    /** The person switched workspace since: nothing of the action shows any more, and its replica is not on screen. */
    left,
    /** Call one `api` function in the workspace of the action. */
    send: <T>(fn: () => T): T => (left() ? inWorkspace(slugNow(made), fn) : fn()),
  }
}

export type Action = ReturnType<typeof startAction>
