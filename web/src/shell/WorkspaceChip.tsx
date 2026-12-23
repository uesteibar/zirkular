import type { Workspace } from '../api'
import { useWorkspaces } from './workspaces'

/** The grays that tell one workspace from the next, in the order of the list. */
const SHADES = 3

/** The picture of a workspace, or else its initial on its own gray. */
export function WorkspaceChip({ workspace }: { workspace: Pick<Workspace, 'id' | 'name' | 'avatar_image'> }) {
  const at = useWorkspaces((s) => s.list.findIndex((w) => w.id === workspace.id))
  const picture = workspace.avatar_image
  return (
    <span className={picture ? 'ws-chip has-img' : 'ws-chip'} data-shade={Math.max(at, 0) % SHADES} aria-hidden="true">
      {picture ? <img src={picture} alt="" /> : [...workspace.name.trim()][0]?.toUpperCase()}
    </span>
  )
}
