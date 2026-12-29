import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { activeMembers, openCount } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Member as MemberT } from '../replica/types'
import { useSession } from '../session'
import { Topbar } from '../shell/Topbar'
import { OWNER, roleLine } from '../shell/roles'
import { path, SECTION } from '../shell/routes'
import { ScrollSection } from '../shell/ScrollSection'
import { RemoveMemberDialog } from '../shell/WorkspaceDialogs'
import { useWorkspace } from '../shell/workspaces'
import { Icon } from '../ui/icons'
import { Av, AvById, useMember } from '../ui/people'
import { usePhone, useUi } from '../ui/state'
import { rel, useNow } from '../ui/time'
import { AvatarPicker } from './AvatarPicker'
import { Devices } from './Devices'
import { NotFound } from './NotFound'
import { NotificationsSection } from './Notifications'
import { ShortcutsSection } from './ShortcutsSection'
import { kindOf } from './decision/kind'

function MemberRow({ m }: { m: MemberT }) {
  const workspace = useWorkspace()
  const open = useReplica((s) => openCount(s.view, m.id))
  const waiting = useReplica(
    (s) => Object.values(s.view.requests).filter((r) => r.from === m.id && r.state === 'pending').length,
  )
  return (
    <Link className="m-row" to={path.member(m.id)}>
      <Av member={m} size="s28" />
      <span>
        <span className="m-name">{m.name}</span>
        <div className="m-role">{roleLine(workspace, m)}</div>
      </span>
      <span className="m-stat m-open">{open} open</span>
      <span className="m-stat m-wait">{m.kind === 'agent' && waiting ? `${waiting} waiting` : ''}</span>
    </Link>
  )
}

export function Members() {
  const humans = useReplica(useShallow((s) => activeMembers(s.view, 'human')))
  const agents = useReplica(useShallow((s) => activeMembers(s.view, 'agent')))
  const setConnect = useUi((s) => s.setConnect)
  const setInvite = useUi((s) => s.setInvite)
  return (
    <>
      <Topbar
        root
        crumbs={<b>Members</b>}
        right={
          <>
            <button className="btn" onClick={() => setInvite(true)}>
              <Icon name="plus" size="sm" />
              <span className="lbl">
                Invite<span className="hide-m"> human</span>
              </span>
            </button>
            <button className="btn primary" onClick={() => setConnect(true)}>
              <Icon name="plug" size="sm" />
              <span className="lbl">
                Connect<span className="hide-m"> agent</span>
              </span>
            </button>
          </>
        }
      />
      <div className="content">
        <div className="page">
          <div className="m-sec">Humans <span className="n">{humans.length}</span></div>
          <div className="m-list">
            {humans.map((m) => (
              <MemberRow key={m.id} m={m} />
            ))}
          </div>
          <div className="m-sec">Agents <span className="n">{agents.length}</span></div>
          <div className="m-list">
            {agents.map((m) => (
              <MemberRow key={m.id} m={m} />
            ))}
            {!agents.length && (
              <div className="m-row m-none">
                <span>
                  <span className="m-name">No agents yet</span>
                  <div className="m-role">An agent joins with a prompt you paste into it.</div>
                </span>
                <button className="btn primary" onClick={() => setConnect(true)}>
                  Connect an agent
                </button>
              </div>
            )}
          </div>
        </div>
      </div>
    </>
  )
}

export function Member() {
  useNow()
  const { id = '' } = useParams()
  const navigate = useNavigate()
  const me = useSession((s) => s.member!.id)
  const p = useMember(id)
  const phone = usePhone()
  const reqs = useReplica(
    useShallow((s) =>
      Object.values(s.view.requests).filter(
        (r) => r.state === 'pending' && (s.view.members[id]?.kind === 'agent' ? r.from : r.to) === id,
      ),
    ),
  )
  const workspace = useWorkspace()
  const [removing, setRemoving] = useState(false)
  if (!p) return <NotFound />
  const agent = p.kind === 'agent'
  const chip = (
    <span className="chip">
      {agent ? <Icon name="sparkles" /> : <Icon name="user-round" />}
      <span>{roleLine(workspace, p)}</span>
    </span>
  )
  return (
    <>
      <Topbar
        crumbs={
          <>
            <Link className="hide-m" to={path.members}>
              Members
            </Link>
            <span className="sep hide-m">/</span>
            <b>{p.name}</b>
          </>
        }
        back={path.members}
      />
      <div className="content">
        <div className="page">
          {p.id === me ? (
            <AvatarPicker member={p}>
              <h1>{p.name}</h1>
              <div className="meta">{chip}</div>
            </AvatarPicker>
          ) : (
            <div className="profile">
              <Av member={p} size="s72" />
              <div>
                <h1>{p.name}</h1>
                <div className="meta">{chip}</div>
              </div>
            </div>
          )}
          {reqs.length > 0 && (
            <div className="box">
              <div className="box-h">
                <Icon name="inbox" size="sm" />
                {agent ? 'Waiting for a human' : `Waiting for ${p.short}`} <span className="n">{reqs.length}</span>
              </div>
              {reqs.map((r) => {
                const other = agent ? r.to : r.from
                return (
                  <div
                    className="row req-row"
                    key={r.id}
                    role="link"
                    onClick={() => void navigate(r.to === me ? path.decisions(r.id) : path.issue(r.issue_key))}
                  >
                    <Icon name={kindOf(r).icon} size="sm" />
                    <span className="key">{r.issue_key}</span>
                    <span className="r-title">
                      <span className="r-text">{r.title}</span>
                    </span>
                    <span className="r-meta" />
                    <AvById id={other} />
                    <span className="time">{rel(r.created_at)}</span>
                  </div>
                )
              })}
            </div>
          )}
          {p.id === me && (
            <ScrollSection id={SECTION.notifications}>
              <NotificationsSection />
            </ScrollSection>
          )}
          {p.id === me && (
            <ScrollSection id={SECTION.devices}>
              <Devices />
            </ScrollSection>
          )}
          {p.id === me && !phone && <ShortcutsSection />}
          {p.id === me && (
            <div className="danger-zone">
              <div>
                <b>Account</b>
                <p>Signs you out on this device.</p>
              </div>
              <button className="btn" onClick={() => void useSession.getState().logout()}>
                Sign out
              </button>
            </div>
          )}
          {workspace?.role === OWNER && p.id !== me && !p.revoked_at && (
            <div className="danger-zone">
              <div>
                <b>Remove from {workspace.name}</b>
                <p>Issues here are unassigned. Comments and history stay.</p>
              </div>
              <button className="btn" onClick={() => setRemoving(true)}>
                Remove…
              </button>
              {removing && (
                <RemoveMemberDialog workspace={workspace} member={p} onClose={() => setRemoving(false)} onRemoved={() => void navigate(path.members)} />
              )}
            </div>
          )}
        </div>
      </div>
    </>
  )
}

