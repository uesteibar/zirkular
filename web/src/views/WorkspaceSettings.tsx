import { useState } from 'react'
import { useShallow } from 'zustand/react/shallow'
import { api, type Workspace, type WorkspaceRole } from '../api'
import { activeMembers } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Member } from '../replica/types'
import { useSession } from '../session'
import { MEMBER, OWNER, ROLE_NAMES, roleIn } from '../shell/roles'
import { path, SECTION } from '../shell/routes'
import { ScrollSection } from '../shell/ScrollSection'
import { Topbar } from '../shell/Topbar'
import { DeleteWorkspaceDialog, RemoveMemberDialog, SlugField } from '../shell/WorkspaceDialogs'
import { slugProblem } from '../shell/workspaceSlug'
import { putWorkspace, useWorkspace } from '../shell/workspaces'
import { Icon } from '../ui/icons'
import { openMenu } from '../ui/menu'
import { Av } from '../ui/people'
import { showToast } from '../ui/toast'
import { WorkspacePicture } from './WorkspacePicture'

const REMOVE = 'remove'

/** `/:workspace/settings`: its name and address, who is in it, and its end. An owner changes them; a member reads them. */
export function WorkspaceSettings() {
  const workspace = useWorkspace()
  const [deleting, setDeleting] = useState(false)
  if (!workspace) return null
  const owner = workspace.role === OWNER
  return (
    <>
      <Topbar crumbs={<b>Workspace settings</b>} back={path.members} />
      <div className="content">
        <div className="page">
          {/* A name or address changed elsewhere starts the form again. */}
          {owner ? <General key={workspace.name + '/' + workspace.slug} workspace={workspace} /> : <GeneralRead workspace={workspace} />}
          <ScrollSection id={SECTION.people}>
            <People workspace={workspace} />
          </ScrollSection>
          {owner && (
            <div className="danger-zone ws-end">
              <div>
                <b>Delete {workspace.name}</b>
                <p>Only once its shared projects are transferred or deleted.</p>
              </div>
              <button className="btn danger" onClick={() => setDeleting(true)}>
                Delete…
              </button>
              {deleting && <DeleteWorkspaceDialog workspace={workspace} onClose={() => setDeleting(false)} />}
            </div>
          )}
        </div>
      </div>
    </>
  )
}

function GeneralRead({ workspace }: { workspace: Workspace }) {
  return (
    <div className="box">
      <div className="box-h">General</div>
      <WorkspacePicture workspace={workspace} />
      <div className="nf-row ws-set">
        <span>Name</span>
        <span className="ws-val">{workspace.name}</span>
      </div>
      <div className="nf-row ws-set">
        <span>Address</span>
        <span className="ws-val">
          {window.location.host}/{workspace.slug}
        </span>
      </div>
      <div className="nf-note">Only an owner can change them.</div>
    </div>
  )
}

function General({ workspace }: { workspace: Workspace }) {
  const [name, setName] = useState(workspace.name)
  const [slug, setSlug] = useState(workspace.slug)
  const [busy, setBusy] = useState(false)
  const [refusal, setRefusal] = useState<string | null>(null)
  const moved = slug !== workspace.slug
  const changed = moved || name.trim() !== workspace.name
  const problem = refusal ?? (moved ? slugProblem(slug) : null)

  const save = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!changed || busy) return
    setBusy(true)
    setRefusal(null)
    try {
      const answer = await api.updateWorkspace(workspace.slug, { name: name.trim(), slug })
      putWorkspace(answer.workspace)
      showToast('Workspace saved')
    } catch (err) {
      setRefusal(err instanceof Error ? err.message : 'Could not save the workspace')
      setBusy(false)
    }
  }
  const reset = () => {
    setName(workspace.name)
    setSlug(workspace.slug)
    setRefusal(null)
  }

  return (
    <form className="box" onSubmit={(e) => void save(e)}>
      <div className="box-h">General</div>
      <WorkspacePicture workspace={workspace} />
      <label className="nf-row ws-set">
        <span>Name</span>
        <input
          className="ws-in"
          value={name}
          onChange={(e) => {
            setName(e.target.value)
            setRefusal(null)
          }}
          autoComplete="off"
        />
      </label>
      <label className="nf-row ws-set">
        <span>Address</span>
        <SlugField
          value={slug}
          onChange={(v) => {
            setSlug(v)
            setRefusal(null)
          }}
        />
      </label>
      {changed && (
        <div className="ws-save">
          <span className={'ws-save-note' + (problem ? ' nf-error' : '')} role={problem ? 'alert' : undefined}>
            {problem ?? (moved ? `Links that start with /${workspace.slug} will stop working.` : '')}
          </span>
          <button className="btn" type="button" onClick={reset}>
            Cancel
          </button>
          <button className="btn primary" type="submit" disabled={busy || !name.trim() || (moved && !!slugProblem(slug))}>
            Save
          </button>
        </div>
      )}
    </form>
  )
}

function People({ workspace }: { workspace: Workspace }) {
  const members = useReplica(useShallow((s) => [...activeMembers(s.view, 'human'), ...activeMembers(s.view, 'agent')]))
  const [removing, setRemoving] = useState<Member | null>(null)
  return (
    <>
      <div className="m-sec">
        Members <span className="n">{members.length}</span>
      </div>
      <div className="m-list">
        {members.map((m) => (
          <div className="m-row ws-m" key={m.id}>
            <Av member={m} size="s28" />
            <span>
              <span className="m-name">{m.name}</span>
              {m.email && <div className="m-role">{m.email}</div>}
            </span>
            <Role workspace={workspace} member={m} onRemove={() => setRemoving(m)} />
          </div>
        ))}
      </div>
      {removing && <RemoveMemberDialog workspace={workspace} member={removing} onClose={() => setRemoving(null)} />}
    </>
  )
}

function Role({ workspace, member, onRemove }: { workspace: Workspace; member: Member; onRemove: () => void }) {
  const me = useSession((s) => s.member!.id)
  const agent = member.kind === 'agent'
  const role = roleIn(workspace, member.id)
  const label = agent ? 'Agent' : ROLE_NAMES[role]
  if (workspace.role !== OWNER) return <span className="m-stat">{label}</span>

  const setRole = async (to: WorkspaceRole) => {
    try {
      const answer = await api.setWorkspaceRole(workspace.slug, member.id, to)
      putWorkspace(answer.workspace)
    } catch (e) {
      showToast(e instanceof Error ? e.message : 'Could not change the role', 'x')
    }
  }
  // The server refuses it too: a workspace keeps at least one owner.
  const last = role === OWNER && workspace.owners.length === 1
  const kept = last ? { disabled: true, note: 'The only owner' } : {}
  const open = (anchor: Element) =>
    openMenu(anchor, {
      sig: 'role-' + member.id,
      kind: 'pick',
      title: member.name,
      search: false,
      items: [
        ...(agent ? [] : [OWNER, MEMBER].map((r) => ({ id: r, label: ROLE_NAMES[r], ...(r === MEMBER ? kept : {}) }))),
        {
          id: REMOVE,
          label: member.id === me ? 'Leave workspace…' : 'Remove from workspace…',
          lead: <Icon name={member.id === me ? 'log-out' : 'user-round-x'} size="sm" />,
          divided: !agent,
          ...kept,
        },
      ],
      selected: () => (agent ? [] : [role]),
      onPick: (id) => {
        if (id === REMOVE) onRemove()
        else if (id !== role) void setRole(id as WorkspaceRole)
      },
    })
  return (
    <button className="ws-role" aria-haspopup="menu" aria-label={`${label}, ${member.name}`} onClick={(e) => open(e.currentTarget)}>
      {label}
      <Icon name="chevron-down" size="sm" />
    </button>
  )
}
