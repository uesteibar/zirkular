import type { Workspace, WorkspaceRole } from '../api'
import type { Member } from '../replica/types'

export const OWNER: WorkspaceRole = 'owner'
export const MEMBER: WorkspaceRole = 'member'

export const ROLE_NAMES: Record<WorkspaceRole, string> = { owner: 'Owner', member: 'Member' }

export const roleIn = (workspace: Workspace | undefined, id: string): WorkspaceRole => (workspace?.owners.includes(id) ? OWNER : MEMBER)

/** What a member is in a workspace, with the title they have, if any: "Owner · Founder". */
export const roleLine = (workspace: Workspace | undefined, m: Member) =>
  m.kind === 'agent' ? 'Agent' : [ROLE_NAMES[roleIn(workspace, m.id)], m.role].filter(Boolean).join(' · ')
