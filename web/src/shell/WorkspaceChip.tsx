import type { Workspace } from '../api'
import { useWorkspaces } from './workspaces'

/** The grays that tell one workspace from the next, in the order of the list. */
const SHADES = 3

/** The initial of a workspace on its own gray. */
export function WorkspaceChip({ workspace }: { workspace: Pick<Workspace, 'id' | 'name'> }) {
  const at = useWorkspaces((s) => s.list.findIndex((w) => w.id === workspace.id))
  return (
    <span className="ws-chip" data-shade={Math.max(at, 0) % SHADES} aria-hidden="true">
      {[...workspace.name.trim()][0]?.toUpperCase()}
    </span>
  )
}
