import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { revokeMember } from '../replica/actions'
import { activeMembers, issuesOf, openCount, STATUS_FLOW } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Member as MemberT } from '../replica/types'
import { useSession } from '../session'
import { Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { Icon } from '../ui/icons'
import { Av, AvById, useMember } from '../ui/people'
import { useUi } from '../ui/state'
import { rel, useNow } from '../ui/time'
import { AvatarPicker } from './AvatarPicker'
import { Devices } from './Devices'
import { IssueRow } from './IssueRow'
import { NotFound } from './NotFound'
import { kindOf } from './decision/kind'

function MemberRow({ m }: { m: MemberT }) {
  const open = useReplica((s) => openCount(s.view, m.id))
  const waiting = useReplica(
    (s) => Object.values(s.view.requests).filter((r) => r.from === m.id && r.state === 'pending').length,
  )
  return (
    <Link className="m-row" to={path.member(m.id)}>
      <Av member={m} size="s28" />
      <span>
        <span className="m-name">{m.name}</span>
        <div className="m-role">{m.kind === 'agent' ? 'Agent' : m.role}</div>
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
  const issues = useReplica(
    useShallow((s) =>
      issuesOf(s.view)
        .filter((i) => i.assignee_id === id && i.status !== 'canceled')
        .sort((a, b) => STATUS_FLOW.indexOf(b.status) - STATUS_FLOW.indexOf(a.status) || a.updated_at - b.updated_at),
    ),
  )
  const reqs = useReplica(
    useShallow((s) =>
      Object.values(s.view.requests).filter(
        (r) => r.state === 'pending' && (s.view.members[id]?.kind === 'agent' ? r.from : r.to) === id,
      ),
    ),
  )
  const [confirming, setConfirming] = useState(false)
  if (!p) return <NotFound />
  const agent = p.kind === 'agent'
  const chip = (
    <span className="chip">
      {agent ? <Icon name="sparkles" /> : <Icon name="user-round" />}
      <span>{agent ? 'Agent' : p.role}</span>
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
                    className="row"
                    key={r.id}
                    role="link"
                    onClick={() => void navigate(r.to === me ? path.decisions(r.id) : path.issue(r.issue_key))}
                  >
                    <Icon name={kindOf(r).icon} size="sm" />
                    <span className="key">{r.issue_key}</span>
                    <span className="r-title">
                      <span>{r.title}</span>
                    </span>
                    <span className="r-meta" />
                    <AvById id={other} />
                    <span className="time">{rel(r.created_at)}</span>
                  </div>
                )
              })}
            </div>
          )}
          <div className="box">
            <div className="box-h">
              Assigned <span className="n">{issues.length}</span>
            </div>
            {issues.length ? issues.map((i) => <IssueRow key={i.key} issue={i} />) : <div className="list-foot">No issues assigned.</div>}
          </div>
          {p.id === me && <Devices />}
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
          {agent && (
            <div className="danger-zone">
              <div>
                <b>Token</b>
                <p>Revoking signs {p.short} out. Its issues and history stay.</p>
              </div>
              {confirming ? (
                <span style={{ display: 'flex', gap: 8 }}>
                  <button className="btn" onClick={() => setConfirming(false)}>
                    Keep
                  </button>
                  <button
                    className="btn primary"
                    onClick={() => {
                      void revokeMember(p.id).then(() => navigate(path.members))
                    }}
                  >
                    Revoke now
                  </button>
                </span>
              ) : (
                <button className="btn" onClick={() => setConfirming(true)}>
                  Revoke token
                </button>
              )}
            </div>
          )}
        </div>
      </div>
    </>
  )
}

